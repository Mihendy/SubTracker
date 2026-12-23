package ru.mihendy.subtracker.data.local

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.delay
import org.json.JSONException
import timber.log.Timber
import org.json.JSONObject
import ru.mihendy.subtracker.data.*
import java.io.IOException
import java.time.LocalDate

internal class RoomCacheStore(
    private val db: SubTrackerDatabase,
    private val legacy: SubscriptionStorage,
) : CacheStore {
    private val subscriptions = db.subscriptions()

    override val changes = subscriptions.observe().retryWhen { error, _ ->
        if (error !is SQLiteException) return@retryWhen false
        Timber.w(error, "Повторяем чтение подписок")
        delay(3000)
        true
    }.map { rows -> rows.map { it.domain() } }

    override suspend fun initialize() = databaseCall {
        db.withTransaction {
            // Метаданные появляются в той же транзакции, что и импорт, даже для пустого списка.
            if (db.metadata().get() == null) {
                legacy.load()
                replace(legacy.items, legacy.journal)
            } else {
                val today = LocalDate.now()
                val original = items()
                val current = original.filterNot { it.endDate?.isBefore(today) == true }
                    .map { it.rolledForward(today) }
                if (current != original) writeItems(current)
            }
        }
        Unit
    }

    override suspend fun items() = databaseCall { subscriptions.all().map { it.domain() } }

    override suspend fun get(id: SubscriptionId) = databaseCall { subscriptions.get(id.value)?.domain() }

    override suspend fun journal() = databaseCall {
        val metadata = checkNotNull(db.metadata().get())
        val pending = db.pending().all().map { row ->
            val item = row.payload?.let {
                Subscription.parse(JSONObject(it)) ?: throw IOException("Повреждена очередь синхронизации")
            }
            PendingChange(SubscriptionId(row.subscriptionId), item, row.changedAt)
        }
        SyncJournal(metadata.owner, pending, metadata.lastChange)
    }

    override suspend fun replace(items: List<Subscription>, journal: SyncJournal) = databaseCall {
        db.withTransaction {
            writeItems(items)
            db.pending().clear()
            db.pending().insert(journal.pending.mapIndexed { index, change ->
                PendingChangeEntity(index.toLong(), change.id.value, change.item?.json?.toString(), change.changedAt)
            })
            db.metadata().save(SyncMetadataEntity(journal.owner, journal.lastChange))
        }
    }

    private suspend fun writeItems(items: List<Subscription>) {
        val previous = subscriptions.all().associateBy { it.uid }
        val rows = items.associateBy { it.uid }.values.mapIndexed { index, item -> item.entity(index) }
        val ids = rows.mapTo(mutableSetOf()) { it.uid }
        (previous.keys - ids).forEach { subscriptions.delete(it) }
        val changed = rows.filter { previous[it.uid] != it }
        if (changed.size == 1) subscriptions.save(changed.single())
        else if (changed.isNotEmpty()) subscriptions.save(changed)
    }

    private suspend fun <T> databaseCall(block: suspend () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw IOException("Повреждена очередь синхронизации", e)
    } catch (e: SQLiteException) {
        throw IOException("Ошибка локальной базы подписок", e)
    }
}
