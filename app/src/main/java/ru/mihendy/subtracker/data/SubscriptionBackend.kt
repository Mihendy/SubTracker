package ru.mihendy.subtracker.data

import kotlinx.coroutines.delay
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

interface SubscriptionBackend {
    suspend fun load(): List<Subscription>
    suspend fun save(item: Subscription)
    suspend fun delete(id: SubscriptionId)
}

/** Учебная заглушка. Ошибка на первой и затем на каждой третьей попытке чтения. */
class StubSubscriptionBackend : SubscriptionBackend {
    private val loads = AtomicInteger()

    override suspend fun load(): List<Subscription> {
        val attempt = loads.getAndIncrement()
        Timber.i("Бэкенд: загрузка подписок, попытка %d", attempt + 1)
        delay(700)
        if (attempt % 3 == 0) throw IOException("Имитированная ошибка загрузки подписок")
        return emptyList()
    }

    override suspend fun save(item: Subscription) {
        Timber.i("Бэкенд: запись подписки uid=%s", item.uid)
        delay(350)
    }

    override suspend fun delete(id: SubscriptionId) {
        Timber.i("Бэкенд: удаление подписки uid=%s", id)
        delay(350)
    }
}
