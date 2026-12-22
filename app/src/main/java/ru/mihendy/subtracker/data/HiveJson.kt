package ru.mihendy.subtracker.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Одинаковый локальный uid у двух пользователей даёт разные UUID объектов Hive. */
internal fun hiveId(userId: String, uid: SubscriptionId): String =
    UUID.nameUUIDFromBytes("SubTracker:$userId:${uid.value}".encodeToByteArray()).toString()

/** Сохраняем исходный JSON, чтобы при PATCH не потерять поля, добавленные другим клиентом. */
internal class HiveSnapshot(response: JSONObject, private val userId: String) {
    val revision = response.revision()
    private val objects = linkedMapOf<String, JSONObject>()
    private val otherIds = mutableSetOf<String>()

    // Пропуск битой записи в полном списке означал бы для Hive команду удалить её.
    val subscriptions = response.entries("objects").mapNotNull { obj ->
        val id = obj.text("id")
        if (objects.put(id, obj) != null) throw InvalidSyncResponse()
        obj.subscription(id, userId).also { if (it == null) otherIds.add(id) }
    }

    /** Повтор после потери ответа PATCH может обнаружить уже выполненное удаление. */
    fun checkChange(change: PendingChange, serverTime: Long, deviceId: String): SyncResult? {
        val id = hiveId(userId, change.id)
        if (id in otherIds) throw InvalidSyncResponse()
        if (change.item != null) return null
        val obj = objects[id] ?: return SyncResult(subscriptions, deletedAt = serverTime)
        // Удаление передаётся отсутствием объекта, сервер не увидит время этой операции.
        val changedAt = obj.number("changed_at")
        val sameSecondOnAnotherDevice =
            changedAt == change.changedAt && obj.text("last_updated_by") != deviceId
        if (changedAt > change.changedAt || sameSecondOnAnotherDevice) return SyncResult(subscriptions)
        return null
    }

    fun patch(change: PendingChange, deviceId: String): String {
        val id = hiveId(userId, change.id)
        if (id in otherIds) throw InvalidSyncResponse()
        val updated = objects.toMutableMap()
        val item = change.item
        if (item == null) {
            updated.remove(id)
        } else {
            val payload = item.json.put("userId", userId)
            if (item.uid != change.id || Subscription.parse(payload) == null) throw InvalidSyncResponse()
            val created = objects[id]?.number("created_at") ?: change.changedAt
            updated[id] = JSONObject()
                .put("id", id)
                .put("payload", payload)
                .put("created_at", created)
                .put("changed_at", change.changedAt)
                .put("last_updated_by", deviceId)
        }
        return JSONObject().put("objects", JSONArray(updated.values)).toString()
    }

    fun results(response: JSONObject, change: PendingChange, serverTime: Long): SyncResult {
        if (response.revision() < revision) throw InvalidSyncResponse()
        // В ответ входят и удалённые записи.
        val expected = objects.keys.toMutableSet()
        val changedId = hiveId(userId, change.id)
        if (change.item != null) expected.add(changedId)
        var deletedAt: Long? = null
        val items = response.entries("results").mapNotNull { result ->
            val id = result.text("id")
            if (!expected.remove(id)) throw InvalidSyncResponse()
            when (result.text("action")) {
                "removed" -> {
                    if (change.item == null && changedId == id) deletedAt = serverTime
                    null
                }
                "kept" -> {
                    if (result.has("object") && result.isNull("object")) null
                    else returnedObject(result, id)
                }
                "added", "updated" -> returnedObject(result, id)
                else -> throw InvalidSyncResponse()
            }
        }
        if (expected.isNotEmpty()) throw InvalidSyncResponse()
        return SyncResult(items, deletedAt)
    }

    private fun returnedObject(result: JSONObject, id: String): Subscription? {
        val obj = result.optJSONObject("object") ?: throw InvalidSyncResponse()
        val item = obj.subscription(id, userId)
        if ((item == null) != (id in otherIds)) throw InvalidSyncResponse()
        return item
    }
}

/** Hive хранит данные разных приложений. Чужие объекты остаются только в полном списке. */
private fun JSONObject.subscription(id: String, userId: String): Subscription? {
    number("created_at")
    number("changed_at")
    text("last_updated_by")
    if (text("id") != id || !has("payload")) throw InvalidSyncResponse()
    val payload = optJSONObject("payload") ?: return null
    if (payload.opt("userId") != userId) return null
    if (!payload.has("uid") && !payload.has("nextPaymentDate") && !payload.has("price")) return null
    val item = Subscription.parse(payload) ?: throw InvalidSyncResponse()
    if (hiveId(userId, item.uid) != id) throw InvalidSyncResponse()
    return item
}

private fun JSONObject.entries(key: String): List<JSONObject> {
    val array = optJSONArray(key) ?: throw InvalidSyncResponse()
    return List(array.length()) { array.optJSONObject(it) ?: throw InvalidSyncResponse() }
}

private fun JSONObject.revision(): Long {
    if (text("status") != "ok") throw InvalidSyncResponse()
    return number("revision")
}

private fun JSONObject.number(key: String): Long {
    // getLong может округлить дробь или принять строку, но ревизия должна быть целой.
    val value = opt(key) as? Number ?: throw InvalidSyncResponse()
    if (value !is Int && value !is Long) throw InvalidSyncResponse()
    return value.toLong().takeIf { it >= 0 } ?: throw InvalidSyncResponse()
}

private fun JSONObject.text(key: String): String =
    (opt(key) as? String)?.takeIf { it.isNotBlank() } ?: throw InvalidSyncResponse()
