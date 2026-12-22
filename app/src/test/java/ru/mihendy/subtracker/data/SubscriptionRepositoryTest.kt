package ru.mihendy.subtracker.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate

class SubscriptionRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(): File = File(tmp.root, "subscriptions.json")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val auth = SyncCredentials("OAuth", "test-token")
    private val store = object : CredentialStore {
        var current: SyncCredentials? = null
        override fun read() = current
        override fun write(credentials: SyncCredentials?) { current = credentials }
    }

    @After
    fun finish() = runBlocking {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
        Unit
    }

    private fun repository(backend: SubscriptionBackend = TestBackend(), retry: Long = 50) =
        SubscriptionRepository(cache(), backend, store, scope, retry)

    private fun cache() = SubscriptionCache(object : CacheStore {
        private val storage = SubscriptionStorage(file())
        override val changes = kotlinx.coroutines.flow.MutableStateFlow(emptyList<Subscription>())
        override suspend fun initialize() {
            storage.load()
            changes.value = storage.items
        }
        override suspend fun items() = storage.items
        override suspend fun get(id: SubscriptionId) = storage.items.firstOrNull { it.uid == id }
        override suspend fun journal() = storage.journal
        override suspend fun replace(items: List<Subscription>, journal: SyncJournal) {
            storage.replace(items, journal)
            changes.value = storage.items
        }
    })

    private open class TestBackend : SubscriptionBackend {
        val commands = mutableListOf<PendingChange>()
        val remote = linkedMapOf<SubscriptionId, Subscription>()

        override suspend fun account(credentials: SyncCredentials) = SyncAccount(credentials.token, "test.user")
        override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult {
            if (pending != null) {
                commands.add(pending)
                if (pending.item == null) remote.remove(pending.id) else remote[pending.id] = pending.item
            }
            return SyncResult(remote.values.toList())
        }
    }

    private suspend fun SubscriptionRepository.awaitItems(
        match: (List<Subscription>) -> Boolean,
    ): List<Subscription> = withTimeout(3000) {
        checkNotNull(items.first { it != null && match(it) })
    }

    private suspend fun SubscriptionRepository.awaitStatus(status: SyncStatus) {
        withTimeout(3_000) { syncState.first { it.status == status } }
    }

    private fun sub(name: String) = Subscription(
        name = name,
        price = Money(BigDecimal("100"), Money.RUB),
        // Дата в будущем, чтобы load() не счёл подписку просроченной
        nextPaymentDate = LocalDate.now().plusDays(5),
        importance = Importance.NORMAL,
    )

    @Test
    fun items_nullUntilLoaded() = runBlocking {
        val repository = repository()
        assertNull(repository.items.value)
        repository.load()
        assertEquals(emptyList<Subscription>(), repository.awaitItems { it == emptyList<Subscription>() })
    }

    @Test
    fun save_updatesItemsAndFile() = runBlocking {
        val a = sub("A")
        val repository = repository()
        assertTrue(repository.save(a))
        assertEquals(listOf(a), repository.awaitItems { it == listOf(a) })

        // Новый репозиторий читает то же самое из файла
        val reopened = repository()
        reopened.load()
        assertEquals(listOf(a), reopened.awaitItems { it == listOf(a) })
    }

    @Test
    fun save_beforeLoad_keepsExistingSubscriptions() = runBlocking {
        val a = sub("A")
        repository().save(a)

        // Сохраняем, не вызвав load(): старая подписка из файла не должна пропасть
        val b = sub("B")
        val repository = repository()
        repository.save(b)
        assertEquals(listOf(a, b), repository.awaitItems { it == listOf(a, b) })
    }

    @Test
    fun save_unreadableFile_doesNotOverwriteIt() = runBlocking {
        val broken = "{"
        file().writeText(broken)
        val repository = repository()
        assertFalse(repository.save(sub("A")))
        assertEquals(broken, file().readText())
        assertNull(repository.items.value)
    }

    @Test
    fun delete_removesFromItemsAndFile() = runBlocking {
        val a = sub("A")
        val b = sub("B")
        val repository = repository()
        repository.save(a)
        repository.save(b)

        assertTrue(repository.delete(a.uid))
        assertEquals(listOf(b), repository.awaitItems { it == listOf(b) })

        val reopened = repository()
        reopened.load()
        assertEquals(listOf(b), reopened.awaitItems { it == listOf(b) })
    }

    @Test
    fun delete_unknownId_returnsFalse() = runBlocking {
        val repository = repository()
        repository.save(sub("A"))
        assertFalse(repository.delete(SubscriptionId("нет-такого")))
        assertEquals(1, repository.awaitItems { it.size == 1 }.size)
    }

    @Test
    fun deleteThenSave_restoresSameSubscription() = runBlocking {
        // Так работает «Отменить» после свайпа: та же подписка с тем же uid
        val a = sub("A")
        val repository = repository()
        repository.save(a)
        repository.delete(a.uid)
        repository.save(a)
        assertEquals(listOf(a), repository.awaitItems { it == listOf(a) })
    }

    @Test
    fun get_findsById_loadingFileIfNeeded() = runBlocking {
        val a = sub("A")
        repository().save(a)

        val repository = repository()
        assertEquals(a, repository.get(a.uid))
        assertNull(repository.get(SubscriptionId("нет-такого")))
    }

    @Test
    fun save_pastDate_isRolledForward() = runBlocking {
        // В форме выбрали прошлую дату — в список попадает уже следующее списание
        val past = sub("A").copy(nextPaymentDate = LocalDate.now().minusDays(10))
        val repository = repository()
        repository.save(past)
        val saved = repository.awaitItems { it.size == 1 }.single().nextPaymentDate
        assertEquals(past.rolledForward(LocalDate.now()).nextPaymentDate, saved)
        assertFalse(saved.isBefore(LocalDate.now()))
    }
    @Test
    fun cacheSupportsSnapshotsAndOperationsById() = runBlocking {
        val a = sub("A")
        val b = sub("B")
        val cache = cache()
        assertEquals(listOf(a), cache.replace(listOf(a)))
        assertEquals(a, cache.get(a.uid))
        assertEquals(listOf(a, b), cache.save(b))
        val updated = a.copy(name = "A2")
        assertEquals(listOf(updated, b), cache.save(updated))
        assertEquals(listOf(b), cache.delete(a.uid))
        assertNull(cache.get(a.uid))
        assertEquals(listOf(b), cache().load())
    }

    @Test
    fun concurrentWritesKeepFileAndBackendCommandsInTheSameOrder() = runBlocking {
        val backend = TestBackend()
        val repository = repository(backend)
        repository.connect(auth)
        repository.awaitStatus(SyncStatus.Synced)
        val a = sub("A")
        val b = sub("B")
        val saved = listOf(async { repository.save(a) }, async { repository.save(b) }).awaitAll()
        assertTrue(saved.all { it })
        val snapshot = repository.awaitItems { it.size == 2 }
        assertEquals(setOf(a, b), snapshot.toSet())
        assertTrue(repository.delete(a.uid))
        withTimeout(3000) {
            while (cache().journal().pending.isNotEmpty()) kotlinx.coroutines.delay(10)
        }
        assertEquals(snapshot + listOf(null), backend.commands.map { it.item })
        assertEquals(listOf(b), cache().load())
    }

    @Test
    fun networkFailureKeepsCacheAndIsDeliveredOnlyToOneSubscriber() = runBlocking {
        val backend = object : TestBackend() {
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult =
                throw IOException("offline")
        }
        val a = sub("A")
        cache().replace(listOf(a))
        val repository = repository(backend)
        assertEquals(listOf(a), repository.load())
        repository.connect(auth)
        repository.awaitStatus(SyncStatus.Retrying)
        assertEquals(listOf(a), repository.awaitItems { it == listOf(a) })
        withTimeout(1_000) { repository.syncErrors.first() }
        assertNull(withTimeoutOrNull(100) { repository.syncErrors.first() })
    }

    @Test
    fun disconnectDuringRequestKeepsLocalCommitAndQueueAcrossRestart() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val backend = object : TestBackend() {
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult {
                if (pending == null) return SyncResult(emptyList())
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val repository = repository(backend)
        repository.connect(auth)
        repository.awaitStatus(SyncStatus.Synced)
        val a = sub("A")
        assertTrue(repository.save(a))
        withTimeout(1_000) { started.await() }
        repository.disconnect()
        assertEquals(SyncStatus.Offline, repository.syncState.value.status)
        assertEquals(listOf(a), cache().load())
        assertNull(withTimeoutOrNull(100) { repository.syncErrors.first() })
        val next = TestBackend()
        val reopened = repository(next)
        reopened.connect(auth)
        reopened.awaitStatus(SyncStatus.Synced)
        assertEquals(listOf(a), next.commands.map { it.item })
    }

    @Test
    fun retryFirstThenApplyLaterChangesWithoutRollingBackUi() = runBlocking {
        val blocked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val backend = object : TestBackend() {
            val attempts = mutableListOf<String?>()
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult {
                if (pending != null) {
                    attempts.add(pending.item?.name)
                    if (attempts.size == 1) {
                        blocked.complete(Unit)
                        release.await()
                        throw SyncHttpException(500)
                    }
                }
                return super.sync(account, pending)
            }
        }
        val repository = repository(backend)
        repository.connect(auth)
        repository.awaitStatus(SyncStatus.Synced)
        val a = sub("A")
        repository.save(a)
        withTimeout(1000) { blocked.await() }
        repository.save(a.copy(name = "A2"))
        repository.delete(a.uid)
        assertTrue(repository.awaitItems { it.isEmpty() }.isEmpty())
        release.complete(Unit)
        repository.awaitStatus(SyncStatus.Retrying)
        repository.awaitStatus(SyncStatus.Synced)
        assertEquals(listOf("A", "A", "A2", null), backend.attempts)
        assertTrue(cache().journal().pending.isEmpty())
        assertEquals(emptyList<Subscription>(), cache().load())
    }

    @Test
    fun firstConnectionImportsOldFileAndRemoteButNeverSendsDeletedNotes() = runBlocking {
        val a = sub("A")
        file().writeText(org.json.JSONArray().put(a.json).toString())
        val remote = sub("B")
        val backend = TestBackend()
        backend.remote[remote.uid] = remote
        val repository = repository(backend)
        val secret = sub("C")
        repository.save(secret)
        repository.delete(secret.uid)
        repository.connect(auth)
        repository.awaitStatus(SyncStatus.Synced)
        assertEquals(listOf(a), backend.commands.map { it.item })
        assertEquals(setOf(a, remote), cache().load().toSet())
    }

    @Test
    fun firstLoginMergesThreeRemoteAndTwoLocalSubscriptionsById() = runBlocking {
        val cloud = listOf(sub("A"), sub("B"), sub("C"))
        val local = listOf(sub("A"), sub("D"))
        val backend = TestBackend()
        cloud.associateByTo(backend.remote) { it.uid }
        val repo = repository(backend)
        local.forEach { repo.save(it) }

        repo.connect(auth)
        repo.awaitStatus(SyncStatus.Synced)

        val expected = (cloud + local).toSet()
        assertEquals(5, expected.size)
        assertEquals(expected, backend.remote.values.toSet())
        assertEquals(expected, cache().load().toSet())
        assertEquals(expected, repo.awaitItems { it.toSet() == expected }.toSet())
        assertEquals(local, backend.commands.map { it.item })
        assertTrue(cache().journal().pending.isEmpty())
    }

    @Test
    fun rejectedProfileNeverContactsCloud() = runBlocking {
        val backend = object : TestBackend() {
            override suspend fun account(credentials: SyncCredentials): SyncAccount =
                throw SyncHttpException(403)
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult =
                error("Запрос без подтверждения Яндекс ID")
        }
        val repo = repository(backend)
        repo.connect(SyncCredentials("OAuth", "invalid"))
        repo.awaitStatus(SyncStatus.Unauthorized)
        assertNull(repo.syncState.value.login)
        assertNull(cache().journal().owner)
    }

    @Test
    fun cloudDenialKeepsLoginAndLocalDataUntilRetry() = runBlocking {
        val backend = object : TestBackend() {
            var denied = true
            var requests = 0
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult {
                requests++
                if (denied) throw SyncHttpException(401)
                return super.sync(account, pending)
            }
        }
        val repo = repository(backend)
        val local = sub("Local")
        repo.save(local)
        repo.connect(SyncCredentials("OAuth", "example"))
        repo.awaitStatus(SyncStatus.CloudDenied)
        assertEquals(2, backend.requests)
        assertEquals("test.user", repo.syncState.value.login)
        assertEquals("test.user", store.read()?.login)
        assertEquals(listOf(local), cache().load())
        assertEquals(local, cache().journal().pending.single().item)
        assertEquals("example", cache().journal().owner)
        backend.denied = false
        repo.refreshFromBackend()
        repo.awaitStatus(SyncStatus.Synced)
        assertEquals(local, backend.remote[local.uid])
        repo.disconnect()
        assertNull(repo.syncState.value.login)
        assertNull(store.read())
    }

    @Test
    fun changedAccountOnRetryCannotBindOrReceiveLocalQueue() = runBlocking {
        val backend = object : TestBackend() {
            var reads = 0
            override suspend fun account(credentials: SyncCredentials) =
                if (reads == 0) SyncAccount("A", "first") else SyncAccount("B", "second")
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult {
                if (reads++ == 0) throw SyncHttpException(401)
                return super.sync(account, pending)
            }
        }
        val repo = repository(backend)
        val local = sub("Local")
        repo.save(local)
        repo.connect(SyncCredentials("OAuth", "example"))
        repo.awaitStatus(SyncStatus.AccountMismatch)
        assertEquals(1, backend.reads)
        assertEquals("first", store.read()?.login)
        assertTrue(backend.commands.isEmpty())
        assertEquals("A", cache().journal().owner)
        assertEquals(local, cache().journal().pending.single().item)
    }

    @Test
    fun firstCloud401RechecksProfileThenSendsChangeOnce() = runBlocking {
        val backend = object : TestBackend() {
            var checks = 0
            var refused = false
            override suspend fun account(credentials: SyncCredentials): SyncAccount {
                checks++
                return super.account(credentials)
            }
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult {
                if (pending != null && !refused) {
                    refused = true
                    throw SyncHttpException(401)
                }
                return super.sync(account, pending)
            }
        }
        val repo = repository(backend)
        val local = sub("Local")
        repo.save(local)
        repo.connect(SyncCredentials("OAuth", "example"))
        repo.awaitStatus(SyncStatus.Synced)
        assertEquals(2, backend.checks)
        assertEquals(local, backend.commands.single().item)
        assertTrue(cache().journal().pending.isEmpty())
    }

    @Test
    fun firstCloudFailureKeepsOfflineQueueBoundAcrossAccountChange() = runBlocking {
        val rejected = object : TestBackend() {
            override suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult =
                throw SyncHttpException(401)
        }
        val first = repository(rejected)
        first.connect(auth)
        first.awaitStatus(SyncStatus.CloudDenied)
        assertEquals(auth.token, cache().journal().owner)
        first.disconnect()
        val backend = TestBackend()
        val repo = repository(backend)
        repo.save(sub("A"))
        repo.connect(auth.copy(token = "other"))
        repo.awaitStatus(SyncStatus.AccountMismatch)
        assertTrue(backend.commands.isEmpty())
        assertEquals(1, cache().journal().pending.size)
    }

    @Test
    fun delayedDeleteMakesUndoNewerThanServerTombstoneEvenAfterRestart() = runBlocking {
        val a = sub("A")
        val cache = cache()
        cache.bind("user")
        cache.save(a)
        cache.accept(cache.journal().pending.first(), SyncResult(listOf(a)))
        cache.delete(a.uid)
        cache.save(a)
        val deletion = cache.journal().pending.first()
        val timestamp = deletion.changedAt + 60
        cache.accept(deletion, SyncResult(emptyList(), timestamp))
        val reopened = this@SubscriptionRepositoryTest.cache()
        assertEquals(listOf(a), reopened.load())
        assertEquals(timestamp + 1, reopened.journal().pending.single().changedAt)
    }

    @Test
    fun failedLocalAckDoesNotRemovePendingChangeOrOverwriteNewerEdits() = runBlocking {
        val cache = cache()
        cache.bind("user")
        val item = sub("Первая версия")
        cache.save(item)
        val head = cache.journal().pending.first()
        val latest = item.copy(name = "Вторая версия")
        cache.save(latest)

        // Вместо файла временно ставим каталог, чтобы атомарная замена не удалась.
        val backup = File(tmp.root, "before.json")
        assertTrue(file().renameTo(backup))
        assertTrue(file().mkdir())
        val result = runCatching { cache.accept(head, SyncResult(listOf(item))) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(head, cache.journal().pending.first())
        assertEquals(listOf(latest), cache.load())
        assertTrue(file().delete())
        assertTrue(backup.renameTo(file()))

        val reopened = this@SubscriptionRepositoryTest.cache()
        assertEquals(2, reopened.journal().pending.size)
        assertEquals(listOf(latest), reopened.accept(head, SyncResult(listOf(item))))
        assertEquals(latest, reopened.journal().pending.single().item)
    }
}
