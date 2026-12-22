package ru.mihendy.subtracker.data

import java.io.IOException

enum class SyncStatus { Offline, Syncing, Synced, Retrying, Unauthorized, CloudDenied, AccountMismatch, Failed }

data class SyncState(val status: SyncStatus, val login: String? = null)

data class SyncAccount(val userId: String, val login: String?, val owner: String = userId)

data class SyncCredentials(val scheme: String, val token: String, val login: String? = null) {
    override fun toString() = "SyncCredentials($scheme)"
}

class SyncHttpException(val status: Int) : IOException("HTTP $status")
class InvalidSyncResponse : IOException("Некорректный ответ сервера")

data class SyncResult(val items: List<Subscription>, val deletedAt: Long? = null)

/** null вместо операции означает только чтение, null вместо подписки — удаление. */
interface SubscriptionBackend {
    suspend fun account(credentials: SyncCredentials): SyncAccount
    suspend fun sync(account: SyncAccount, pending: PendingChange?): SyncResult
}
