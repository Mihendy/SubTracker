package ru.mihendy.subtracker

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import ru.mihendy.subtracker.data.EncryptedCredentialStore
import ru.mihendy.subtracker.data.HiveBackend
import ru.mihendy.subtracker.data.SubscriptionCache
import ru.mihendy.subtracker.data.SubscriptionRepository
import ru.mihendy.subtracker.data.SubscriptionStorage
import java.util.UUID

/** Один экземпляр на процесс, экраны используют общий репозиторий. */
class SubTrackerGraph(context: Context) {
    private val app = context.applicationContext

    val repository by lazy {
        val preferences = app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        val device = preferences.getString("installation", null) ?: UUID.randomUUID().toString().also {
            preferences.edit { putString("installation", it) }
        }
        SubscriptionRepository(
            cache = SubscriptionCache(SubscriptionStorage(app), Dispatchers.IO),
            backend = HiveBackend(
                deviceId = device,
                bearerToken = BuildConfig.HIVE_BEARER_TOKEN,
                generateFails = BuildConfig.HIVE_GENERATE_FAILS,
            ),
            credentials = EncryptedCredentialStore(app.noBackupFilesDir),
        )
    }
}
