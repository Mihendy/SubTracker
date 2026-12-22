package ru.mihendy.subtracker.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.mihendy.subtracker.data.*
import java.io.File
import java.io.IOException
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class RoomCacheTest {
    private suspend fun SubTrackerDatabase.withDatabase(block: suspend (SubTrackerDatabase) -> Unit) {
        try {
            block(this)
        } finally {
            close()
        }
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val item = Subscription(
        name = "Music", price = Money("12.30".toBigDecimal(), Money.RUB),
        nextPaymentDate = LocalDate.now().plusMonths(1), importance = Importance.NORMAL,
    )

    @Test
    fun importOnceAndPreservePendingVersionsAcrossReopen() = runBlocking {
        val file = File.createTempFile("legacy", ".json", context.cacheDir)
        val name = file.name + ".db"
        val legacy = SubscriptionStorage(file)
        val journal = SyncJournal(owner = "test").enqueue(item.uid, item)
        legacy.replace(listOf(item), journal)
        fun open() = Room.databaseBuilder(context, SubTrackerDatabase::class.java, name).build()
        try {
            open().withDatabase { db ->
                val cache = SubscriptionCache(RoomCacheStore(db, legacy))
                assertEquals(listOf(item), cache.load())
                assertEquals(journal, cache.journal())
                val edited = item.copy(name = "New")
                val observed = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(5000) { cache.changes.first { it == listOf(edited) } }
                }
                cache.save(edited)
                assertEquals(listOf(edited), observed.await())
                assertEquals(edited, cache.get(item.uid))
                cache.delete(item.uid)
            }
            open().withDatabase { db ->
                val cache = SubscriptionCache(RoomCacheStore(db, legacy))
                assertTrue(cache.load().isEmpty())
                assertEquals(listOf("Music", "New", null), cache.journal().pending.map { it.item?.name })
                assertEquals("test", cache.journal().owner)
            }
        } finally {
            context.deleteDatabase(name)
            file.delete()
        }
        Unit
    }

    @Test
    fun rollbackWhenQueueWriteFails() = runBlocking {
        Room.inMemoryDatabaseBuilder(context, SubTrackerDatabase::class.java).build().withDatabase { db ->
            val cache = SubscriptionCache(RoomCacheStore(db, SubscriptionStorage(File(context.cacheDir, item.uid.value))))
            cache.replace(listOf(item, item.copy(uid = SubscriptionId.random(), name = "Books")))
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_change BEFORE INSERT ON pending_changes BEGIN SELECT RAISE(ABORT, 'fail'); END"
            )
            try {
                cache.save(item.copy(name = "Lost"))
                fail("Ожидалась ошибка записи")
            } catch (_: IOException) {
                assertEquals(item, cache.get(item.uid))
                assertTrue(cache.journal().pending.isEmpty())
                assertEquals(listOf("Music", "Books"), cache.load().map { it.name })
            }
        }
    }
}
