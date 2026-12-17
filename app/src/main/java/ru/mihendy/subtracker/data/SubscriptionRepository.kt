package ru.mihendy.subtracker.data

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException

/** Локальный кэш хранит актуальные подписки. Бэкенд получает команды в порядке записи. */
class SubscriptionRepository(
    private val cache: SubscriptionCache,
    private val backend: SubscriptionBackend,
) {
    private val writes = Mutex()
    private val _items = MutableStateFlow<List<Subscription>?>(null)
    private val events = Channel<Unit>(
        capacity = Channel.UNLIMITED,
        onUndeliveredElement = { returnSyncError() },
    )

    val items = _items.asStateFlow()

    /** Одноразовые ошибки синхронизации, в том числе когда список закрыт редактором. */
    val syncErrors = events.receiveAsFlow()

    /** Возвращает уведомление в очередь, если экран закрылся до начала показа. */
    fun returnSyncError() {
        events.trySend(Unit)
    }

    suspend fun load(): List<Subscription> = writes.withLock { loadIfNeeded() }

    suspend fun get(id: SubscriptionId): Subscription? =
        (_items.value ?: load()).firstOrNull { it.uid == id }

    /** Результат отражает локальную запись, которую можно использовать без сети. */
    suspend fun save(subscription: Subscription): Boolean = write(
        persist = { cache.save(subscription) },
        sendToBackend = { snapshot ->
            backend.save(snapshot.first { it.uid == subscription.uid })
        },
    )

    suspend fun delete(id: SubscriptionId): Boolean = write(
        persist = { cache.delete(id) },
        sendToBackend = { backend.delete(id) },
    )

    /** Сетевой снимок пока учебный. Слияние данных появится при подключении API. */
    suspend fun refreshFromBackend() {
        sync { backend.load() }
    }

    private suspend fun loadIfNeeded(): List<Subscription> =
        _items.value ?: cache.load().also { _items.value = it }

    private suspend fun write(
        persist: suspend () -> List<Subscription>?,
        sendToBackend: suspend (List<Subscription>) -> Unit,
    ): Boolean = writes.withLock {
        val updated = try {
            loadIfNeeded()
            currentCoroutineContext().ensureActive()
            // Запись файла и публикация снимка завершаются вместе при отмене экрана.
            withContext(NonCancellable) {
                persist()?.also { _items.value = it }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            Timber.e(e, "Не удалось записать подписки в кэш")
            return false
        }
        currentCoroutineContext().ensureActive()
        if (updated == null) return false

        sync { sendToBackend(updated) }
        true
    }

    private suspend fun sync(operation: suspend () -> Unit) {
        try {
            operation()
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            Timber.w(e, "Не удалось синхронизировать подписки")
            events.send(Unit)
        }
    }
}
