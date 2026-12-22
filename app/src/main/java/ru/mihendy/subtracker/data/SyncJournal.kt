package ru.mihendy.subtracker.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/** Сохраняем каждую версию подписки, чтобы повтор не отправил более позднюю правку. */
data class PendingChange(val id: SubscriptionId, val item: Subscription?, val changedAt: Long)

/** Журнал записывается атомарно вместе с видимым списком. Время операций в секундах. */
internal data class SyncJournal(
    val owner: String? = null,
    val pending: List<PendingChange> = emptyList(),
    val lastChange: Long = 0,
) {
    fun enqueue(id: SubscriptionId, item: Subscription?): SyncJournal {
        // Сервер при равенстве времени оставляет свою версию, в том числе при отмене удаления.
        val time = maxOf(Instant.now().epochSecond, lastChange + 1)
        // До первого входа отправлять историю правок и удалённые заметки нельзя.
        val queue = if (owner == null) pending.filterNot { it.id == id } else pending
        val next = if (owner == null && item == null) queue else queue + PendingChange(id, item, time)
        return copy(pending = next, lastChange = time)
    }

    fun confirmed(sent: PendingChange, deletedAt: Long?): SyncJournal {
        check(pending.firstOrNull() == sent)
        val rest = pending.drop(1)
        if (deletedAt == null) return copy(pending = rest)

        // При отложенном удалении сервер ставит время получения запроса. Для «Отменить»
        // нужна версия новее этой отметки, даже если на телефоне отменили вчера.
        var time: Long = deletedAt
        val adjusted = rest.map { change ->
            if (change.id != sent.id) change else {
                time = maxOf(time + 1, change.changedAt)
                change.copy(changedAt = time)
            }
        }
        return copy(pending = adjusted, lastChange = maxOf(lastChange, time))
    }

    /** Поверх ответа сервера применяем только ещё не подтверждённые операции. */
    fun applyTo(remote: List<Subscription>): List<Subscription> {
        val byId = remote.associateByTo(linkedMapOf()) { it.uid }
        for (change in pending) {
            if (change.item == null) byId.remove(change.id) else byId[change.id] = change.item
        }
        val today = LocalDate.now()
        return byId.values.filterNot { it.endDate?.isBefore(today) == true }
            .map { it.rolledForward(today) }
    }

    fun json(items: JSONArray): JSONObject {
        val queue = JSONArray()
        for (change in pending) {
            queue.put(JSONObject()
                .put("id", change.id.value)
                .put("item", change.item?.json ?: JSONObject.NULL)
                .put("changedAt", change.changedAt))
        }
        return JSONObject().put("items", items).put("pending", queue)
            .put("owner", owner ?: JSONObject.NULL).put("lastChange", lastChange)
    }

    companion object {
        fun parse(json: JSONObject): SyncJournal {
            val queue = json.getJSONArray("pending")
            val changes = List(queue.length()) { index ->
                val row = queue.getJSONObject(index)
                val id = row.getString("id")
                if (id.isBlank()) throw JSONException("Пустой id операции")
                val item = if (row.get("item") == JSONObject.NULL) null else {
                    Subscription.parse(row.getJSONObject("item"))?.takeIf { it.uid.value == id }
                        ?: throw JSONException("Повреждена операция сохранения")
                }
                PendingChange(SubscriptionId(id), item, row.getLong("changedAt"))
            }
            val owner = if (json.get("owner") == JSONObject.NULL) null else json.getString("owner")
            return SyncJournal(owner, changes, json.getLong("lastChange"))
        }
    }
}
