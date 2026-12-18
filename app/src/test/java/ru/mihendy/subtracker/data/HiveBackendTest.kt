package ru.mihendy.subtracker.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class HiveBackendTest {
    @get:Rule val server = MockWebServer()
    private val backend by lazy {
        HiveBackend(
            deviceId = "android",
            bearerToken = "abc",
            generateFails = 35,
            objectsUrl = server.url("/todo/objects").toString(),
            accountUrl = server.url("/info?format=json").toString(),
        )
    }

    private val account = SyncAccount("345", "test.user")
    private val oauth = SyncCredentials("OAuth", "xyz")
    private val music = Subscription(
        name = "Музыка",
        price = Money("12.90".toBigDecimal(), Money.RUB),
        nextPaymentDate = LocalDate.of(2028, 1, 1),
        importance = Importance.NORMAL,
    )
    private val cloud = music.copy(uid = SubscriptionId.random(), name = "Облако")
    private val save = PendingChange(music.uid, music, 123)
    private val delete = save.copy(item = null)

    private fun id(item: Subscription) = hiveId(account.userId, item.uid)

    private fun row(item: Subscription, userId: String = account.userId) = JSONObject()
        .put("id", hiveId(userId, item.uid))
        .put("payload", item.json.put("userId", userId))
        .put("created_at", 42)
        .put("changed_at", 100)
        .put("last_updated_by", "phone")

    private fun enqueue(body: String, code: Int = 200) {
        server.enqueue(
            MockResponse().setResponseCode(code).setBody(body)
                .setHeader("Date", "Wed, 21 Oct 2015 07:28:00 GMT"),
        )
    }

    private fun snapshot(vararg rows: JSONObject, revision: Long = 7) =
        enqueue("""{"status":"ok","revision":$revision,"objects":[${rows.joinToString()}]}""")

    private fun result(item: Subscription, action: String, obj: JSONObject? = row(item)) =
        """{"id":"${id(item)}","action":"$action","object":$obj}"""

    private fun results(vararg rows: String) =
        enqueue("""{"status":"ok","revision":9,"results":[${rows.joinToString()}]}""")

    @Test
    fun failureProbabilityHasInclusiveBoundsAndZeroDisablesInjection() = runBlocking {
        for (probability in listOf(-1, 101)) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                HiveBackend("test", "abc", generateFails = probability)
            }
        }
        for (probability in listOf(0, 100)) {
            val client = HiveBackend(
                deviceId = "test",
                bearerToken = "abc",
                generateFails = probability,
                objectsUrl = server.url("/todo/objects").toString(),
            )
            snapshot()
            if (probability == 100) enqueue("{}", 500) else results(result(music, "added"))
            val response = runCatching { client.sync(account, save) }
            if (probability == 100) {
                assertEquals(500, (response.exceptionOrNull() as SyncHttpException).status)
            } else {
                assertEquals(listOf(music), response.getOrThrow().items)
            }
            assertNull(server.takeRequest().getHeader("X-Generate-Fails"))
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method)
            assertEquals(if (probability == 0) null else "100", patch.getHeader("X-Generate-Fails"))
        }
    }

    @Test
    fun loadUsesBearerAndDoesNotPatch() = runBlocking {
        snapshot(row(music))
        assertEquals(listOf(music), backend.sync(account, null).items)
        assertEquals(1, server.requestCount)
        val get = server.takeRequest()
        assertEquals("GET", get.method)
        assertEquals("/todo/objects", get.path)
        assertEquals("Bearer abc", get.getHeader("Authorization"))
        assertNull(get.getHeader("X-Generate-Fails"))
    }

    @Test
    fun oauthOnlyGoesToYandexAndHiveGetsBearer() = runBlocking {
        enqueue("""{"id":"345","login":"test.user","display_name":"User"}""")
        val verified = backend.account(oauth)
        assertEquals("345", verified.userId)
        assertEquals("test.user", verified.login)
        val get = server.takeRequest()
        assertEquals("/info?format=json", get.path)
        assertEquals("OAuth xyz", get.getHeader("Authorization"))
        assertNull(get.getHeader("X-Generate-Fails"))
        snapshot()
        results(result(music, "added"))
        backend.sync(verified, save)
        assertEquals("Bearer abc", server.takeRequest().getHeader("Authorization"))
        val patch = server.takeRequest()
        assertEquals("Bearer abc", patch.getHeader("Authorization"))
        val payload = JSONObject(patch.body.readUtf8()).getJSONArray("objects").getJSONObject(0)
            .getJSONObject("payload")
        assertEquals("345", payload.getString("userId"))
        assertEquals(music.uid.value, payload.getString("uid"))
        assertFalse(payload.has("login"))
    }

    @Test
    fun updateKeepsOtherRecordsAndAcceptsServerVersionOnTie() = runBlocking {
        val remote = music.copy(name = "Другая версия")
        val other = row(cloud)
        other.getJSONObject("payload").put("extra", "метка")
        val latest = row(remote).put("changed_at", save.changedAt)
        snapshot(latest, other)
        results(result(remote, "kept", latest), result(cloud, "kept"))
        assertEquals(listOf(remote, cloud), backend.sync(account, save).items)

        assertEquals("Bearer abc", server.takeRequest().getHeader("Authorization"))
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/todo/objects", patch.path)
        assertEquals("Bearer abc", patch.getHeader("Authorization"))
        assertEquals("7", patch.getHeader("X-Last-Known-Revision"))
        assertEquals("35", patch.getHeader("X-Generate-Fails"))
        val objects = JSONObject(patch.body.readUtf8()).getJSONArray("objects")
        assertEquals(2, objects.length())
        val edited = objects.getJSONObject(0)
        assertEquals(music, Subscription.parse(edited.getJSONObject("payload")))
        assertEquals(42L, edited.getLong("created_at"))
        assertEquals(save.changedAt, edited.getLong("changed_at"))
        assertEquals("android", edited.getString("last_updated_by"))
        val untouched = objects.getJSONObject(1)
        assertEquals(id(cloud), untouched.getString("id"))
        assertEquals("phone", untouched.getString("last_updated_by"))
        assertEquals(100L, untouched.getLong("changed_at"))
        assertEquals("метка", untouched.getJSONObject("payload").getString("extra"))
        assertEquals(cloud, Subscription.parse(untouched.getJSONObject("payload")))
    }

    @Test
    fun conflictFetchesLatestRevisionAndReappliesOnlyPendingChange() = runBlocking {
        snapshot()
        enqueue("""{"errors":["unsynchronizedData"]}""", 400)
        snapshot(row(cloud), revision = 8)
        results(result(cloud, "kept"), result(music, "added"))
        assertEquals(listOf(cloud, music), backend.sync(account, save).items)
        for (i in 0..1) {
            assertEquals("GET", server.takeRequest().method)
            val patch = server.takeRequest()
            assertEquals((7 + i).toString(), patch.getHeader("X-Last-Known-Revision"))
            val rows = JSONObject(patch.body.readUtf8()).getJSONArray("objects")
            assertEquals(i + 1, rows.length())
            if (i == 1) assertEquals(id(cloud), rows.getJSONObject(0).getString("id"))
            val added = rows.getJSONObject(i)
            assertEquals(save.changedAt, added.getLong("changed_at"))
            assertEquals(save.changedAt, added.getLong("created_at"))
        }
    }

    @Test
    fun deleteOmitsOnlyItsTargetAndIgnoresRemovedObjectInReply() = runBlocking {
        snapshot(row(music), row(cloud))
        results(result(music, "removed"), result(cloud, "kept"))
        assertEquals(SyncResult(listOf(cloud), 1445412480L), backend.sync(account, delete))
        server.takeRequest()
        val rows = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("objects")
        assertEquals(1, rows.length())
        assertEquals(id(cloud), rows.getJSONObject(0).getString("id"))
    }

    @Test
    fun repeatedOrObsoleteDeleteDoesNotSendPatch() = runBlocking {
        snapshot(row(cloud))
        snapshot(row(music).put("changed_at", 124))
        snapshot(row(music).put("changed_at", delete.changedAt))
        assertEquals(SyncResult(listOf(cloud), 1445412480L), backend.sync(account, delete))
        assertEquals(SyncResult(listOf(music)), backend.sync(account, delete))
        assertEquals(SyncResult(listOf(music)), backend.sync(account, delete))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun acceptsUpdatedItemAndRespectsServerTombstone() = runBlocking {
        snapshot(row(music))
        results(result(music, "updated"))
        assertEquals(listOf(music), backend.sync(account, save).items)
        snapshot()
        results(result(music, "kept", null))
        assertEquals(SyncResult(emptyList()), backend.sync(account, save))
    }

    @Test
    fun foreignPayloadIsPreservedButNeverShownOrOverwritten() = runBlocking {
        val todo = row(cloud).put("payload", JSONObject("""{"title":"Чай","done":true}"""))
        snapshot(todo)
        results(result(cloud, "kept", todo), result(music, "added"))
        assertEquals(SyncResult(listOf(music)), backend.sync(account, save))
        server.takeRequest()
        val rows = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("objects")
        val untouched = rows.getJSONObject(0)
        assertEquals(id(cloud), untouched.getString("id"))
        assertEquals("Чай", untouched.getJSONObject("payload").getString("title"))
        assertTrue(untouched.getJSONObject("payload").getBoolean("done"))

        for (item in listOf(cloud, null)) {
            snapshot(todo)
            val change = PendingChange(cloud.uid, item, 123)
            val error = runCatching { backend.sync(account, change) }.exceptionOrNull()
            assertTrue(error is InvalidSyncResponse)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun retryPreservesOtherUsersLatestChangeEvenWhenLocalIdsMatch() = runBlocking {
        val other = music.copy(name = "Другая подписка")
        val edited = other.copy(name = "Обновлено на другом телефоне")
        val first = row(other, "678")
        val latest = row(edited, "678").put("changed_at", 150)
        latest.getJSONObject("payload").put("otherField", "сохранить")
        val foreignId = latest.getString("id")
        assertFalse(foreignId == id(music))
        snapshot(first)
        enqueue("""{"errors":["unsynchronizedData"]}""", 400)
        snapshot(latest, revision = 8)
        results(
            """{"id":"$foreignId","action":"kept","object":$latest}""",
            result(music, "added"),
        )

        assertEquals(listOf(music), backend.sync(account, save).items)
        for (expected in listOf(first, latest)) {
            assertEquals("GET", server.takeRequest().method)
            val patch = server.takeRequest()
            val objects = JSONObject(patch.body.readUtf8()).getJSONArray("objects")
            assertEquals(2, objects.length())
            assertEquals(expected.toString(), objects.getJSONObject(0).toString())
            assertEquals(id(music), objects.getJSONObject(1).getString("id"))
        }
        snapshot(latest, row(music))
        assertEquals(listOf(edited), backend.sync(SyncAccount("678", null), null).items)
    }

    @Test
    fun deletionOmitsOnlyActiveUsersRowAndKeepsUnassignedRecords() = runBlocking {
        val other = row(music, "678")
        val legacy = row(cloud).put("id", cloud.uid.value).put("payload", cloud.json)
        val untouched = listOf(other, legacy)
        snapshot(row(music), other, legacy)
        results(
            result(music, "removed"),
            *untouched.map { obj ->
                """{"id":"${obj.getString("id")}","action":"kept","object":$obj}"""
            }.toTypedArray(),
        )

        assertTrue(backend.sync(account, delete).items.isEmpty())
        server.takeRequest()
        val objects = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("objects")
        assertEquals(2, objects.length())
        untouched.forEachIndexed { index, obj ->
            assertEquals(obj.toString(), objects.getJSONObject(index).toString())
        }
        snapshot(other, legacy)
        assertTrue(backend.sync(account, delete).items.isEmpty())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun conflictingOwnerCannotBeOverwrittenOrDeleted() = runBlocking {
        val conflict = row(music, "678").put("id", id(music))
        for (change in listOf(save, delete)) {
            snapshot(conflict)
            val error = runCatching { backend.sync(account, change) }.exceptionOrNull()
            assertTrue(error is InvalidSyncResponse)
            assertEquals("GET", server.takeRequest().method)
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun brokenGetNeverTriggersDestructivePatch() = runBlocking {
        snapshot(row(music), row(cloud).put("payload", JSONObject().put("price", 1).put("userId", account.userId)))
        snapshot(row(music), row(music))
        snapshot(row(music).put("id", id(cloud)))
        enqueue("""{"status":"ok","revision":0.5,"objects":[]}""")
        enqueue("не JSON")
        repeat(5) {
            val error = runCatching { backend.sync(account, save) }.exceptionOrNull()
            assertTrue(error is InvalidSyncResponse)
            assertEquals("GET", server.takeRequest().method)
        }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun incompleteOrInvalidResultsCannotReplaceLocalData() = runBlocking {
        val kept = result(cloud, "kept")
        for (invalid in listOf(
            arrayOf(result(music, "added")),
            arrayOf(kept, result(music, "updated", row(cloud))),
            arrayOf(kept, result(music, "updated", null)),
            arrayOf(kept, result(music, "unknown")),
            arrayOf(kept, kept),
        )) {
            snapshot(row(cloud))
            results(*invalid)
            val error = runCatching { backend.sync(account, save) }.exceptionOrNull()
            assertTrue(error is InvalidSyncResponse)
        }
    }

    @Test
    fun errorsOtherThanRevisionConflictAreReturnedToQueue() = runBlocking {
        for (code in listOf(400, 401, 500)) {
            snapshot()
            enqueue("""{"errors":["other"]}""", code)
            val error = runCatching { backend.sync(account, save) }.exceptionOrNull()
            assertEquals(code, (error as SyncHttpException).status)
        }
        assertEquals(6, server.requestCount)
    }

    @Test
    fun secondConflictReturnsControlToQueue() = runBlocking {
        repeat(2) {
            snapshot()
            enqueue("""{"errors":["unsynchronizedData"]}""", 400)
        }
        val error = runCatching { backend.sync(account, save) }.exceptionOrNull()
        assertEquals(400, (error as SyncHttpException).status)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun cancellationStopsWaitingForGetAndPreventsPatch() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.IO) { backend.sync(account, save) }
        assertEquals("GET", server.takeRequest(3, TimeUnit.SECONDS)?.method)
        withTimeout(3_000) { job.cancelAndJoin() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun redirectsAreNotFollowed() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/redirect"))
        snapshot()
        val error = runCatching { backend.sync(account, null) }.exceptionOrNull()
        assertEquals(302, (error as SyncHttpException).status)
        assertEquals(1, server.requestCount)
    }
}
