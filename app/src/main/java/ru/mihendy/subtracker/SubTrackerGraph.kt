package ru.mihendy.subtracker

import android.content.Context
import kotlinx.coroutines.Dispatchers
import ru.mihendy.subtracker.data.StubSubscriptionBackend
import ru.mihendy.subtracker.data.SubscriptionCache
import ru.mihendy.subtracker.data.SubscriptionRepository
import ru.mihendy.subtracker.data.SubscriptionStorage

/** Источники данных и репозиторий общие для всех экранов на время жизни процесса. */
class SubTrackerGraph(context: Context) {
    val repository = SubscriptionRepository(
        cache = SubscriptionCache(SubscriptionStorage(context), Dispatchers.IO),
        backend = StubSubscriptionBackend(),
    )
}
