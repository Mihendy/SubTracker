package ru.mihendy.subtracker.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Все обращения к файловому хранилищу выполняются под одним мьютексом на IO. */
class SubscriptionCache(
    private val storage: SubscriptionStorage,
    private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()
    private var loaded = false

    suspend fun load(): List<Subscription> = access { storage.items }

    suspend fun get(id: SubscriptionId): Subscription? =
        access { storage.items.firstOrNull { it.uid == id } }

    suspend fun replace(items: List<Subscription>): List<Subscription> = access {
        storage.replace(items)
        storage.items
    }

    suspend fun save(item: Subscription): List<Subscription> = access {
        val items = storage.items.toMutableList()
        val normalized = item.rolledForward(LocalDate.now())
        val index = items.indexOfFirst { it.uid == item.uid }
        if (index == -1) items.add(normalized) else items[index] = normalized
        storage.replace(items)
        storage.items
    }

    /** Возвращает новый снимок или null, если подписки с таким id не было. */
    suspend fun delete(id: SubscriptionId): List<Subscription>? = access {
        val previous = storage.items
        val updated = previous.filterNot { it.uid == id }
        if (updated.size == previous.size) {
            null
        } else {
            storage.replace(updated)
            storage.items
        }
    }

    private suspend fun <T> access(operation: () -> T): T = mutex.withLock {
        withContext(io) {
            if (!loaded) {
                storage.load()
                loaded = true
            }
            operation()
        }
    }
}
