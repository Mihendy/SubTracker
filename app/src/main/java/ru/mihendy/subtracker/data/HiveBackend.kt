package ru.mihendy.subtracker.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class HiveBackend(
    private val deviceId: String,
    bearerToken: String,
    private val generateFails: Int = 0,
    private val objectsUrl: String = "https://hive.mrdekk.ru/todo/objects",
    private val accountUrl: String = "https://login.yandex.ru/info?format=json",
) : SubscriptionBackend {
    init {
        require(generateFails in 0..100) { "Вероятность ошибки должна быть от 0 до 100" }
    }

    private val hiveAuth = SyncCredentials("Bearer", bearerToken)
    private val storageId = bearerToken.encodeUtf8().sha256().hex()

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            val auth = request.tag(SyncCredentials::class.java) ?: throw SyncHttpException(401)
            if (auth.scheme !in listOf("Bearer", "OAuth") ||
                auth.token.isEmpty() || auth.token.any { it !in '!'..'~' }
            ) throw SyncHttpException(401)
            val signed = request.newBuilder()
                .header("Authorization", "${auth.scheme} ${auth.token}")
                .build()
            chain.proceed(signed)
        }
        .build()

    override suspend fun account(credentials: SyncCredentials): SyncAccount = withContext(Dispatchers.IO) {
        if (credentials.scheme != "OAuth") throw SyncHttpException(401)
        val info = send(credentials, Request.Builder().url(accountUrl)).json()
        val userId = info.opt("id") as? String
        if (userId.isNullOrBlank()) throw InvalidSyncResponse()
        val login = (info.opt("login") as? String)?.takeIf { it.isNotBlank() }
        // Привязка очереди учитывает и пользователя, и хранилище Hive.
        SyncAccount(userId, login, "Hive:$storageId:$userId")
    }

    override suspend fun sync(
        account: SyncAccount,
        pending: PendingChange?,
    ): SyncResult = withContext(Dispatchers.IO) {
        // Один немедленный повтор с новой ревизией. Дальше повторами управляет очередь.
        repeat(2) {
            val get = send(hiveAuth, Request.Builder().url(objectsUrl))
            val snapshot = HiveSnapshot(get.json(), account.userId)
            if (pending == null) return@withContext SyncResult(snapshot.subscriptions)
            snapshot.checkChange(pending, get.serverTime, deviceId)?.let { return@withContext it }
            val body = snapshot.patch(pending, deviceId)
            val patch = Request.Builder().url(objectsUrl)
                .header("X-Last-Known-Revision", snapshot.revision.toString())
                .patch(body.toRequestBody("application/json".toMediaType()))
            if (generateFails > 0) patch.header("X-Generate-Fails", generateFails.toString())
            val response = send(hiveAuth, patch)
            if (response.isRevisionConflict()) return@repeat
            return@withContext snapshot.results(response.json(), pending, response.serverTime)
        }
        throw SyncHttpException(400)
    }

    private suspend fun send(credentials: SyncCredentials, request: Request.Builder): Reply =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request.tag(SyncCredentials::class.java, credentials).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val reply = response.use {
                            val service = if (call.request().url.toString() == accountUrl) "Yandex ID" else "Hive"
                            Timber.d("Sync %s %s HTTP %d", service, call.request().method, it.code)
                            val time = it.headers.getDate("Date")?.toInstant() ?: Instant.now()
                            Reply(it.code, it.body?.string().orEmpty(), time.epochSecond)
                        }
                        continuation.resume(reply)
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }

    private data class Reply(val status: Int, val body: String, val serverTime: Long) {
        fun json(): JSONObject {
            if (status != 200) throw SyncHttpException(status)
            return try {
                JSONObject(body)
            } catch (_: JSONException) {
                throw InvalidSyncResponse()
            }
        }

        fun isRevisionConflict(): Boolean {
            if (status != 400) return false
            val errors = try {
                JSONObject(body).optJSONArray("errors")
            } catch (_: JSONException) {
                null
            } ?: return false
            return (0 until errors.length()).any { errors.opt(it) == "unsynchronizedData" }
        }
    }
}
