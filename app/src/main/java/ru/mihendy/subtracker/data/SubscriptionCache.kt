package ru.mihendy.subtracker.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal interface CacheStore {
    val changes: Flow<List<Subscription>>
    suspend fun initialize()
    suspend fun items(): List<Subscription>
    suspend fun get(id: SubscriptionId): Subscription?
    suspend fun journal(): SyncJournal
    suspend fun replace(items: List<Subscription>, journal: SyncJournal = SyncJournal())
}

/** Единственный писатель. Последовательность чтения и записи защищена общим мьютексом. */
class SubscriptionCache internal constructor(private val storage: CacheStore) {
    internal val changes get() = storage.changes
    private val mutex = Mutex()
    private var loaded = false

    suspend fun load(): List<Subscription> = access { storage.items() }

    suspend fun get(id: SubscriptionId): Subscription? =
        access { storage.get(id) }

    suspend fun replace(items: List<Subscription>): List<Subscription> = access {
        storage.replace(items)
        storage.items()
    }

    suspend fun save(item: Subscription): List<Subscription> = access {
        val items = storage.items().toMutableList()
        val normalized = item.rolledForward(LocalDate.now())
        val index = items.indexOfFirst { it.uid == item.uid }
        if (index == -1) items.add(normalized) else items[index] = normalized
        storage.replace(items, storage.journal().enqueue(item.uid, normalized))
        items
    }

    /** Возвращает новый снимок или null, если подписки с таким id не было. */
    suspend fun delete(id: SubscriptionId): List<Subscription>? = access {
        val previous = storage.items()
        val updated = previous.filterNot { it.uid == id }
        if (updated.size == previous.size) {
            null
        } else {
            storage.replace(updated, storage.journal().enqueue(id, null))
            updated
        }
    }

    internal suspend fun journal(): SyncJournal = access { storage.journal() }

    internal suspend fun bind(owner: String) = access {
        // До первого входа часть записей могла истечь или изменить дату платежа.
        val journal = storage.journal()
        val changes = journal.pending.associateBy { it.id }
        val now = java.time.Instant.now().epochSecond
        val initial = storage.items().map { item ->
            PendingChange(item.uid, item, changes[item.uid]?.changedAt ?: now)
        }
        storage.replace(storage.items(), journal.copy(owner = owner, pending = initial))
    }

    /** Запрос мог выполняться долго. За это время в конце очереди появились новые правки. */
    internal suspend fun accept(
        sent: PendingChange?,
        remote: SyncResult,
    ): List<Subscription> = access {
        val journal = storage.journal()
        val next = if (sent == null) journal else journal.confirmed(sent, remote.deletedAt)
        val items = next.applyTo(remote.items)
        if (next != journal || items != storage.items()) storage.replace(items, next)
        items
    }

    private suspend fun <T> access(operation: suspend () -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!loaded) {
                storage.initialize()
                loaded = true
            }
            operation()
        }
    }
}
