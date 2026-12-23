package com.uroboros.safety

import java.util.Locale

/**
 * «Дом» хранит выход из нормы (нагрев, утомление, критическая зона) и обрыв
 * работы модели сторожем. Здесь правило записи, хранение строкой и строка
 * прибора; ни Android, ни файлов — затем и вынесено, чтобы закрепить тестами.
 * Хранит [HomeEventStore], пишут ProcessObjects (зона) и llm.LlmEngine (обрыв).
 *
 * ПОЧЕМУ ЗАПИСЬ. Зона и счётчики сторожа живут в памяти процесса: после комы,
 * перезапуска или просто через час о перегреве не остаётся следа, и
 * рассказать о нём агент не может — модель свой нагрев не помнит и выдумала
 * бы его. В приборе остаётся факт: что, когда, какое число и
 * что сделал код.
 *
 * ВЫХОД ИЗ НОРМЫ — ЭПИЗОД, А НЕ КАЖДОЕ ПОКАЗАНИЕ. Зона может прыгать у границы
 * много раз за минуту. Поэтому выход из нормы открывает эпизод, возврат в
 * норму закрывает его, а внутри копится худшее: самая строгая зона, самая
 * высокая температура, самый низкий заряд.
 *
 * ОБРЫВ — ОТДЕЛЬНОЕ СОБЫТИЕ. Это мера, которую принял код (безопасность
 * устройства выше работы, ARCHITECTURE.md §0), а не состояние: один обрыв —
 * одна запись.
 *
 * Сводки доступны в приборе «Дом». Запись события не даёт повода
 * начать разговор или занять место вопроса в следующем ответе.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - событий до появления записи не знает;
 *  - эпизод, открытый перед комой, закрывается первым показанием нормы после
 *    подъёма: его конец — время подъёма, а не настоящий конец. Первое
 *    показание после подъёма — начальная «норма» сторожа (см.
 *    DeviceSafetyWatchdog.zone), поэтому эпизод, идущий через кому, делится
 *    на два;
 *  - вид работы известен только у помеченного вызова. Содержание запроса
 *    и причину, по которой он занял столько времени, не определяет;
 *  - хранит последние [MAX_EVENTS] событий, старшие выпадают.
 */
object HomeEvents {

    /** Сколько событий хранится. Объявленное число, не подобранное. */
    const val MAX_EVENTS = 20

    const val DAY_MS = 24L * 60 * 60 * 1000

    enum class Kind { ZONE, CUT }

    /** В журнале только вид работы. Имена, ключи чатов и текст запроса сюда не попадают. */
    enum class Work(val code: Int, val label: String) {
        SCREEN(1, "ответ в приложении"),
        TELEGRAM(2, "ответ в Telegram"),
        MEMORY(3, "разбор памяти"),
        MIRROR(4, "Зеркало"),
        SEARCH(5, "поиск"),
        CHECK(6, "проверка задания"),
        FORGE(7, "Кузница"),
        CODE(8, "задача Kotlin"),
        TASK(9, "задание из чата"),
        JUDGE(10, "проверка памяти"),
    }

    /** Снимок при остановке. Температура — последнее известное показание батареи. */
    data class Cut(val work: Work?, val heldMs: Long?, val temperature: Double?)

    // GenHold отдаёт длительность и вид одной работы в одном числе.
    // Младший байт — код работы. Ноль означает, что владелец неизвестен.
    fun snapshot(sample: Long, power: PowerState): Cut = Cut(
        Work.values().firstOrNull { it.code == (sample and 255L).toInt() },
        (sample ushr 8).takeIf { it > 0 },
        power.temperatureCelsius.takeIf { power.temperatureKnown && it.isFinite() },
    )

    /**
     * @property at начало эпизода зоны или момент обрыва.
     * @property endedAt конец эпизода; null — эпизод идёт (у обрыва всегда null).
     * @property zone самая строгая зона эпизода; у обрыва null.
     * @property maxTemp самая высокая температура батареи в эпизоде, если читалась.
     * @property minPercent самый низкий заряд в эпизоде, если читался.
     * @property cutByHeat у обрыва: true — опасная зона, false — потолок
     *   непрерывной работы.
     */
    data class Event(
        val kind: Kind,
        val at: Long,
        val endedAt: Long? = null,
        val zone: SafetyZone? = null,
        val maxTemp: Double? = null,
        val minPercent: Int? = null,
        val cutByHeat: Boolean = false,
        val cut: Cut? = null,
    ) {
        val open: Boolean get() = kind == Kind.ZONE && endedAt == null
    }

    /**
     * События после показания сторожа: зона [zone] и питание [power] в момент
     * [at]. null — ничего не меняется (норма без открытого эпизода, или эпизод
     * не стал хуже), тогда и писать нечего.
     */
    fun withZone(events: List<Event>, zone: SafetyZone, power: PowerState, at: Long): List<Event>? {
        val openIndex = events.indexOfLast { it.open }
        val open = events.getOrNull(openIndex)
        val temp = power.temperatureCelsius.takeIf { power.temperatureKnown }
        val percent = power.percent.takeIf { power.percentKnown }
        val next = when {
            zone == SafetyZone.COMFORT -> open?.copy(endedAt = at) ?: return null
            open == null -> return trim(events + Event(Kind.ZONE, at, zone = zone, maxTemp = temp, minPercent = percent))
            else -> open.copy(
                zone = if (zone.ordinal > (open.zone?.ordinal ?: -1)) zone else open.zone,
                maxTemp = listOfNotNull(open.maxTemp, temp).maxOrNull(),
                minPercent = listOfNotNull(open.minPercent, percent).minOrNull(),
            )
        }
        if (next == open) return null
        return events.toMutableList().also { it[openIndex] = next }
    }

    /** События после обрыва работы модели сторожем в момент [at]. */
    fun withCut(events: List<Event>, byHeat: Boolean, at: Long, cut: Cut? = null): List<Event> =
        trim(events + Event(Kind.CUT, at, cutByHeat = byHeat, cut = cut))

    private fun trim(events: List<Event>): List<Event> = events.takeLast(MAX_EVENTS)

    // ---- Хранение строкой ----

    private const val FIELD = ";"

    /** Событие — в строку: поля через «;», пустое — null. */
    fun encode(e: Event): String = listOf(
        e.kind.name, e.at.toString(), e.endedAt?.toString().orEmpty(), e.zone?.name.orEmpty(),
        e.maxTemp?.toString().orEmpty(), e.minPercent?.toString().orEmpty(), if (e.cutByHeat) "1" else "0",
    ).joinToString(FIELD) + (e.cut?.let {
        FIELD + listOf(it.work?.name.orEmpty(), it.heldMs?.toString().orEmpty(),
            it.temperature?.toString().orEmpty()).joinToString(FIELD)
    } ?: "")

    /** Строка — обратно в событие; испорченная строка — null (пропускается, а не роняет чтение). */
    fun decode(line: String): Event? {
        val f = line.split(FIELD)
        // Первые семь полей прежние. Старые события оставляем без догадок о работе.
        if (f.size != 7 && (f.size != 10 || f[0] != Kind.CUT.name)) return null
        return runCatching {
            Event(
                kind = Kind.valueOf(f[0]),
                at = f[1].toLong(),
                endedAt = f[2].ifEmpty { null }?.toLong(),
                zone = f[3].ifEmpty { null }?.let { SafetyZone.valueOf(it) },
                maxTemp = f[4].ifEmpty { null }?.toDouble(),
                minPercent = f[5].ifEmpty { null }?.toInt(),
                cutByHeat = f[6] == "1",
                cut = if (f.size == 7) null else Cut(
                    Work.values().firstOrNull { it.name == f[7] },
                    f[8].toLongOrNull()?.takeIf { it > 0 },
                    f[9].toDoubleOrNull()?.takeIf { it.isFinite() },
                ),
            )
        }.getOrNull()
    }

    private fun details(e: Event): String = buildString {
        val cut = e.cut ?: return@buildString
        cut.work?.let { append(" · ").append(it.label) }
        cut.heldMs?.let {
            val seconds = it / 1000
            append(" · ")
            if (seconds >= 60) append("${seconds / 60} мин ")
            append(if (seconds == 0L) "<1 с" else "${seconds % 60} с")
        }
        cut.temperature?.let { append(" · батарея ").append(String.format(Locale.US, "%.1f", it)).append(" °C") }
    }

    fun describe(e: Event, label: (SafetyZone) -> String, time: (Long) -> String): String = when (e.kind) {
        Kind.CUT -> "сторож оборвал работу модели — " +
            (if (e.cutByHeat) "опасная зона" else "потолок непрерывной работы") + ", ${time(e.at)}${details(e)}"
        Kind.ZONE -> buildString {
            append(e.zone?.let(label) ?: "?")
            if (e.zone == SafetyZone.FATIGUE) append(", сторож замедлял выдачу")
            e.maxTemp?.let { append(", до ").append(String.format(Locale.US, "%.1f", it)).append("°C") }
            e.minPercent?.let { append(", заряд до ").append(it).append("%") }
            append(", ").append(time(e.at)).append(" – ")
            append(e.endedAt?.let(time) ?: "идёт сейчас")
        }
    }
}
