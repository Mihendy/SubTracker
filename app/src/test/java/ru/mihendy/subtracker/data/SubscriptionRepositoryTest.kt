package ru.mihendy.subtracker.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /** Новый репозиторий над тем же файлом — как после перезапуска приложения. */
    private fun repository(backend: SubscriptionBackend = TestBackend()) =
        SubscriptionRepository(cache(), backend)

    private fun cache() = SubscriptionCache(SubscriptionStorage(file()), Dispatchers.IO)

    private open class TestBackend : SubscriptionBackend {
        val commands = mutableListOf<String>()

        override suspend fun load(): List<Subscription> = emptyList()

        override suspend fun save(item: Subscription) {
            commands.add("save:${item.uid}:${item.name}")
        }

        override suspend fun delete(id: SubscriptionId) {
            commands.add("delete:$id")
        }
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
        assertEquals(emptyList<Subscription>(), repository.items.value)
    }

    @Test
    fun save_updatesItemsAndFile() = runBlocking {
        val a = sub("A")
        val repository = repository()
        assertTrue(repository.save(a))
        assertEquals(listOf(a), repository.items.value)

        // Новый репозиторий читает то же самое из файла
        val reopened = repository()
        reopened.load()
        assertEquals(listOf(a), reopened.items.value)
    }

    @Test
    fun save_beforeLoad_keepsExistingSubscriptions() = runBlocking {
        val a = sub("A")
        repository().save(a)

        // Сохраняем, не вызвав load(): старая подписка из файла не должна пропасть
        val b = sub("B")
        val repository = repository()
        repository.save(b)
        assertEquals(listOf(a, b), repository.items.value)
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
        assertEquals(listOf(b), repository.items.value)

        val reopened = repository()
        reopened.load()
        assertEquals(listOf(b), reopened.items.value)
    }

    @Test
    fun delete_unknownId_returnsFalse() = runBlocking {
        val repository = repository()
        repository.save(sub("A"))
        assertFalse(repository.delete(SubscriptionId("нет-такого")))
        assertEquals(1, repository.items.value?.size)
    }

    @Test
    fun deleteThenSave_restoresSameSubscription() = runBlocking {
        // Так работает «Отменить» после свайпа: та же подписка с тем же uid
        val a = sub("A")
        val repository = repository()
        repository.save(a)
        repository.delete(a.uid)
        repository.save(a)
        assertEquals(listOf(a), repository.items.value)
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
        val saved = repository.items.value?.single()?.nextPaymentDate
        assertEquals(past.rolledForward(LocalDate.now()).nextPaymentDate, saved)
        assertFalse(saved?.isBefore(LocalDate.now()) ?: true)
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
        val a = sub("A")
        val b = sub("B")
        val saved = listOf(async { repository.save(a) }, async { repository.save(b) }).awaitAll()
        assertTrue(saved.all { it })
        val snapshot = repository.items.value.orEmpty()
        assertEquals(setOf(a, b), snapshot.toSet())
        assertEquals(snapshot, cache().load())
        assertEquals(snapshot.map { "save:${it.uid}:${it.name}" }, backend.commands)
        assertTrue(repository.delete(a.uid))
        assertEquals("delete:${a.uid}", backend.commands.last())
    }

    @Test
    fun networkFailureKeepsCacheAndIsDeliveredOnlyToOneSubscriber() = runBlocking {
        val backend = object : TestBackend() {
            override suspend fun load(): List<Subscription> = throw IOException("offline")
        }
        val a = sub("A")
        cache().replace(listOf(a))
        val repository = repository(backend)

        assertEquals(listOf(a), repository.load())
        repository.refreshFromBackend()

        assertEquals(listOf(a), repository.items.value)
        withTimeout(1_000) { repository.syncErrors.first() }
        assertNull(withTimeoutOrNull(100) { repository.syncErrors.first() })
    }

    @Test
    fun cancellingBackendWriteLeavesLocalCommitAndDoesNotEmitNetworkError() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val backend = object : TestBackend() {
            override suspend fun save(item: Subscription) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        val repository = repository(backend)
        val a = sub("A")
        val job = launch { repository.save(a) }
        withTimeout(1_000) { started.await() }
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(listOf(a), repository.items.value)
        assertEquals(listOf(a), cache().load())
        assertNull(withTimeoutOrNull(100) { repository.syncErrors.first() })
    }

}
