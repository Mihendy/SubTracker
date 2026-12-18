package ru.mihendy.subtracker.data

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** Один исполнитель на репозиторий. В канале только сигнал, сами операции лежат в файле. */
internal class SubscriptionSync(
    private val cache: SubscriptionCache,
    private val backend: SubscriptionBackend,
    private val credentials: CredentialStore,
    private val scope: CoroutineScope,
    private val retryMillis: Long,
    private val accept: suspend (PendingChange?, SyncResult) -> Unit,
    private val onError: () -> Unit,
) {
    private val session = Mutex()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val current = MutableStateFlow(SyncState(SyncStatus.Offline))
    private var worker: Job? = null
    val state = current.asStateFlow()

    private fun update(status: SyncStatus) {
        current.value = current.value.copy(status = status)
    }

    suspend fun configure(value: SyncCredentials?): Unit = session.withLock {
        if (value != null && (value.scheme != "OAuth" ||
                value.token.isBlank() || value.token.any { it !in '!'..'~' })) {
            update(SyncStatus.Unauthorized)
            return
        }
        withContext(NonCancellable + Dispatchers.IO) {
            worker?.cancelAndJoin()
            worker = null
            try {
                credentials.write(value)
                current.value = SyncState(if (value == null) SyncStatus.Offline else SyncStatus.Syncing)
                if (value != null) start()
            } catch (e: IOException) {
                update(SyncStatus.Failed)
            }
        }
    }

    suspend fun request() = session.withLock { start() }

    private fun start() {
        if (worker?.isActive != true) {
            worker = scope.launch(CoroutineName("SubscriptionSync")) {
                for (request in requests) {
                    if (current.value.status == SyncStatus.AccountMismatch) continue
                    val auth = try {
                        credentials.read()
                    } catch (e: IOException) {
                        update(SyncStatus.Failed)
                        continue
                    } ?: continue
                    synchronize(auth)
                }
            }
        }
        requests.trySend(Unit)
    }

    private suspend fun synchronize(auth: SyncCredentials) {
        current.value = SyncState(SyncStatus.Syncing, auth.login)
        var backoff = retryMillis
        var notified = false
        var retriedAuth = false
        while (true) {
            currentCoroutineContext().ensureActive()
            update(SyncStatus.Syncing)
            var profileVerified = false
            try {
                val account = backend.account(auth)
                profileVerified = true
                val owner = account.owner
                val journal = cache.journal()
                if (journal.owner != null && journal.owner != owner) {
                    current.value = SyncState(SyncStatus.AccountMismatch, account.login)
                    return
                }
                // Обрыв связи с Hive после входа не должен передать очередь следующему пользователю.
                if (journal.owner == null) cache.bind(owner)
                if (account.login != current.value.login) {
                    credentials.write(auth.copy(login = account.login))
                    current.value = SyncState(SyncStatus.Syncing, account.login)
                }
                if (journal.owner == null || journal.pending.isEmpty()) {
                    accept(null, backend.sync(account, null))
                }
                while (true) {
                    val change = cache.journal().pending.firstOrNull() ?: break
                    val remote = backend.sync(account, change)
                    accept(change, remote)
                    backoff = retryMillis
                }
                update(SyncStatus.Synced)
                return
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is SyncHttpException && e.status in setOf(401, 403)) {
                    // После 401 от Hive один раз перепроверяем Яндекс ID и читаем свежую ревизию.
                    if (profileVerified && auth.scheme == "OAuth" && e.status == 401 && !retriedAuth) {
                        retriedAuth = true
                        delay(retryMillis)
                        continue
                    }
                    // Сигнал за время проверки уже учтён. Сами правки остаются в журнале.
                    requests.tryReceive()
                    update(if (profileVerified) SyncStatus.CloudDenied else SyncStatus.Unauthorized)
                    return
                }
                update(SyncStatus.Retrying)
                if (!notified) {
                    onError()
                    notified = true
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }
}
