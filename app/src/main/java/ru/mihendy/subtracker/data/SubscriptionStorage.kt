package ru.mihendy.subtracker.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalDate

/**
 * Хранилище подписок в JSON-файле.
 *
 * Данные держатся в памяти; [save] записывает их в файл, [load] — читает обратно.
 *
 * Граничные случаи:
 * - [add] с уже существующим `uid` заменяет запись на том же месте списка (порядок не меняется);
 * - [remove] несуществующего `uid` ничего не делает и возвращает `false`;
 * - [items] отдаёт копию списка: изменить хранилище снаружи нельзя, а сам снимок
 *   не меняется при последующих add/remove;
 * - [load] полностью заменяет содержимое памяти данными из файла:
 *   - файла нет → пустой список, это не ошибка (первый запуск);
 *   - файл не читается или это повреждённый снимок → IOException, подписки в памяти сохраняются;
 *   - отдельные битые элементы пропускаются, их число возвращается;
 *   - повторяющиеся `uid` в файле — остаётся последняя запись (как при [add]);
 *   - после чтения вызывается [purgeExpired], удалённые просроченные подписки
 *     битыми не считаются;
 *   - затем [rollForward]: прошедшие даты списания сдвигаются на будущее;
 * - [save] при ошибке записи (нет места, нет прав) не бросает исключение,
 *   а логирует его и возвращает `false`.
 *
 * Все действия логируются через Timber (в тестах деревьев нет — логи никуда не идут).
 */
class SubscriptionStorage(private val file: File) {

    /** Хранилище в стандартном файле `filesDir/subscriptions.json` приложения. */
    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    internal var journal = SyncJournal()
        private set

    private val _items = mutableListOf<Subscription>()

    /** Снимок текущих подписок (копия, только для чтения). */
    val items: List<Subscription>
        get() = _items.toList()

    /** Добавляет подписку; если подписка с таким `uid` уже есть — заменяет её. */
    fun add(item: Subscription) {
        if (put(item)) {
            Timber.d("Подписка обновлена: %s (uid=%s)", item.name, item.uid)
        } else {
            Timber.d("Подписка добавлена: %s (uid=%s)", item.name, item.uid)
        }
    }

    /**
     * Кладёт подписку в список без логирования (нужно [load], чтобы не писать
     * в лог каждую прочитанную запись). Возвращает `true`, если заменили существующую.
     */
    private fun put(item: Subscription): Boolean {
        val index = _items.indexOfFirst { it.uid == item.uid }
        if (index >= 0) {
            _items[index] = item
            return true
        }
        _items.add(item)
        return false
    }

    /** Удаляет подписку по [uid]. Возвращает `false`, если такой подписки нет. */
    fun remove(uid: SubscriptionId): Boolean {
        val removed = _items.removeAll { it.uid == uid }
        if (removed) {
            Timber.d("Подписка удалена: uid=%s", uid)
        } else {
            Timber.w("Удаление: подписки с uid=%s нет", uid)
        }
        return removed
    }

    /**
     * Удаляет подписки, у которых [Subscription.endDate] уже прошла (строго раньше [today]).
     * Подписка, заканчивающаяся сегодня, остаётся. Возвращает число удалённых.
     */
    fun purgeExpired(today: LocalDate = LocalDate.now()): Int {
        val before = _items.size
        _items.removeAll { item -> item.endDate?.isBefore(today) ?: false }
        val purged = before - _items.size
        if (purged > 0) Timber.i("Удалено просроченных подписок: %d", purged)
        return purged
    }

    /**
     * Сдвигает прошедшие даты списания вперёд на целое число периодов, чтобы они
     * стали не раньше [today] (см. [Subscription.rolledForward]): если приложение
     * не открывали месяц, ежемесячная подписка покажет следующее списание, а не прошлое.
     * Возвращает число сдвинутых подписок.
     */
    fun rollForward(today: LocalDate = LocalDate.now()): Int {
        var rolled = 0
        _items.replaceAll { item ->
            item.rolledForward(today).also { if (it !== item) rolled++ }
        }
        if (rolled > 0) Timber.i("Сдвинуто дат списания: %d", rolled)
        return rolled
    }

    /**
     * Записывает подписки в файл.
     *
     * @return `true`, если файл записан; `false`, если запись не удалась
     *   (ошибка уже залогирована, данные в памяти не теряются).
     */
    fun save(): Boolean {
        return try {
            writeSnapshot(_items, journal)
            true
        } catch (e: IOException) {
            Timber.e(e, "Не удалось записать %d подписок в %s", _items.size, file.path)
            false
        }
    }

    /** Заменяет файл атомарно и обновляет память только после успешной записи. */
    fun replace(items: List<Subscription>) = replace(items, SyncJournal())

    internal fun replace(items: List<Subscription>, next: SyncJournal) {
        val snapshot = items.associateBy { it.uid }.values.toList()
        writeSnapshot(snapshot, next)
        journal = next
        _items.clear()
        _items.addAll(snapshot)
    }

    private fun writeSnapshot(items: List<Subscription>, next: SyncJournal) {
        val array = JSONArray()
        items.forEach { array.put(it.json) }
        val target = file.absoluteFile.toPath()
        val directory = Files.createDirectories(target.parent)
        val temporary = Files.createTempFile(directory, "subscriptions-", ".tmp")
        try {
            Files.write(temporary, next.json(array).toString().toByteArray(Charsets.UTF_8))
            Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            try {
                Files.deleteIfExists(temporary)
            } catch (e: IOException) {
                Timber.w(e, "Не удалось удалить временный файл %s", temporary)
            }
        }
        Timber.i("Сохранено подписок: %d в %s", items.size, file.path)
    }

    /**
     * Загружает подписки из файла, заменяя текущие, удаляет просроченные
     * и сдвигает прошедшие даты списания.
     *
     * @param today дата для [purgeExpired] и [rollForward]; параметр нужен для тестов.
     * @return число пропущенных битых записей.
     * @throws IOException если файл не удалось прочитать как снимок или старый JSON-массив.
     */
    fun load(today: LocalDate = LocalDate.now()): Int {
        if (!file.exists()) {
            journal = SyncJournal()
            _items.clear()
            Timber.i("Файла %s нет — начинаем с пустого списка", file.path)
            return 0
        }

        val text = file.readText()
        val array: JSONArray
        val restored: SyncJournal?
        try {
            if (text.trimStart().startsWith("[")) {
                array = JSONArray(text)
                restored = null
            } else {
                val json = JSONObject(text)
                array = json.getJSONArray("items")
                restored = SyncJournal.parse(json)
            }
        } catch (e: JSONException) {
            throw IOException("В ${file.path} повреждённый снимок", e)
        }

        _items.clear()
        var skipped = 0
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i)?.let { Subscription.parse(it) }
            if (item != null) put(item) else skipped++
        }
        if (skipped > 0) Timber.w("Пропущено битых записей: %d", skipped)
        purgeExpired(today)
        rollForward(today)
        // В модуле 6 все подписки были только локальными. Берём время старого файла,
        // чтобы повторная загрузка не превращала их в новые правки.
        val timestamp = file.lastModified() / 1000
        journal = restored ?: SyncJournal(
            pending = _items.map { PendingChange(it.uid, it, timestamp) },
            lastChange = timestamp,
        )
        Timber.i("Загружено подписок: %d из %s", _items.size, file.path)
        return skipped
    }

    private companion object {
        const val FILE_NAME = "subscriptions.json"
    }
}
