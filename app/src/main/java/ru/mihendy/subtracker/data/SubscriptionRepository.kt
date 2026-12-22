package ru.mihendy.subtracker.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.IOException

/** Локальный кэш хранит актуальные подписки. Бэкенд получает команды в порядке записи. */
class SubscriptionRepository(
    private val cache: SubscriptionCache,
    backend: SubscriptionBackend,
    credentials: CredentialStore,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    retryMillis: Long = 3_000,
) {
    private val writes = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    private val events = Channel<Unit>(
        capacity = Channel.UNLIMITED,
        onUndeliveredElement = { returnSyncError() },
    )

    private val sync = SubscriptionSync(
        cache, backend, credentials, scope, retryMillis,
        accept = { sent, remote ->
            writes.withLock {
                withContext(NonCancellable) {
                    cache.accept(sent, remote)
                    loaded.complete(Unit)
                }
            }
        },
        onError = ::returnSyncError,
    )
    val syncState = sync.state
    // До завершения импорта нельзя показывать пустую таблицу как загруженный список.
    val items = flow {
        loaded.await()
        emitAll(cache.changes)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Одноразовые ошибки синхронизации, в том числе когда список закрыт редактором. */
    val syncErrors = events.receiveAsFlow()

    /** Возвращает уведомление в очередь, если экран закрылся до начала показа. */
    fun returnSyncError() {
        events.trySend(Unit)
    }

    suspend fun load(): List<Subscription> = writes.withLock { cache.load().also { loaded.complete(Unit) } }

    suspend fun get(id: SubscriptionId): Subscription? =
        cache.get(id).also { loaded.complete(Unit) }

    /** Результат отражает локальную запись, которую можно использовать без сети. */
    suspend fun save(subscription: Subscription): Boolean = write { cache.save(subscription) }

    suspend fun delete(id: SubscriptionId): Boolean = write { cache.delete(id) }

    suspend fun connect(credentials: SyncCredentials) = sync.configure(credentials)

    suspend fun disconnect() = sync.configure(null)

    suspend fun refreshFromBackend() = sync.request()

    private suspend fun write(persist: suspend () -> List<Subscription>?): Boolean {
        try {
            writes.withLock {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    persist()?.also { loaded.complete(Unit) }
                } ?: return false
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            Timber.e(e, "Не удалось записать подписки в кэш")
            return false
        }
        sync.request()
        return true
    }
}
