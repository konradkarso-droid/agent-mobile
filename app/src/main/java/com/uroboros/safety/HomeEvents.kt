package com.uroboros.safety

import java.util.Locale

/**
 * «Дом»: что агент пережил без владельца на своём железе и о чём потом может
 * рассказать, — выход из нормы (нагрев, утомление, критическая зона) и обрыв
 * работы модели сторожем. Здесь правило записи, хранение строкой и строка
 * прибора; ни Android, ни файлов — затем и вынесено, чтобы закрепить тестами.
 * Хранит [HomeEventStore], пишут ProcessObjects (зона) и llm.LlmEngine (обрыв).
 *
 * ПОЧЕМУ ЗАПИСЬ. Зона и счётчики сторожа живут в памяти процесса: после комы,
 * перезапуска или просто через час о перегреве не остаётся следа, и
 * рассказать о нём агент не может — модель свой нагрев не помнит и выдумала
 * бы его. Запись — это факт для будущего рассказа: что, когда, какое число и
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
 * РАССКАЗ ([tell]). То, что агент пережил без владельца, — несказанное
 * (обратная сторона любопытства, memory.dream.CuriosityPressure,
 * «НЕСКАЗАННОЕ»), и у дома оно рассказывается сразу, без накопления: о
 * перегреве, о котором владелец не узнал, нельзя промолчать — он повторится
 * вслепую, а ущерб железу не вернуть. Среди рассказов хода дом первый
 * (безопасность устройства выше всего, ARCHITECTURE.md §0). Факт собирает код:
 * модель свой нагрев не помнит. В приборе по выбору владельца: нагрев, утомление и
 * долгая работа без перерыва — «устал»; опасная зона и обрыв по ней —
 * «пришлось остановиться». Рассказывается худшее несказанное и, если это эпизод зоны,
 * последний подробный обрыв. Остальные — числом. Отдельная строка экрана закрывает только снимок. Идущий эпизод
 * не рассказывается: нынешние показания — дело строки «о себе сейчас»
 * (SelfState), а не рассказа о прошлом.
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

    // ---- Рассказ ----

    /** Когда событие кончилось: эпизод — концом, обрыв — моментом. */
    private fun doneAt(e: Event): Long = e.endedAt ?: e.at

    /** Несказанные события: кончились позже [toldUpTo]; идущий эпизод — нет. */
    fun untold(events: List<Event>, toldUpTo: Long?): List<Event> =
        events.filter { !it.open && (toldUpTo == null || doneAt(it) > toldUpTo) }

    /** Тяжесть для выбора худшего: остановка тяжелее усталости. */
    private fun severity(e: Event): Int = when {
        e.kind == Kind.CUT && e.cutByHeat -> 4
        e.kind == Kind.ZONE && e.zone == SafetyZone.CRITICAL -> 4
        e.kind == Kind.CUT -> 2
        e.zone == SafetyZone.FATIGUE -> 2
        else -> 1
    }

    /** Остановка ли это («пришлось остановиться»), а не усталость. */
    private fun stopped(e: Event): Boolean = severity(e) >= 4

    /** Готовая строка экрана. Отметка относится только к законченным событиям снимка. */
    data class Tell(val line: String, val what: String, val since: Long?, val through: Long) {
        /** Под замком хранилища. Другой путь мог уже показать этот снимок. */
        fun publishIfCurrent(told: Long?, show: (String) -> Unit, mark: (Long) -> Unit): Boolean {
            if (told != since) return false
            show(line)
            mark(through)
            return true
        }
    }

    /** Время берётся с экрана. Выбор событий описан в шапке. */
    fun tell(events: List<Event>, toldUpTo: Long?, time: (Long) -> String): Tell? {
        val untold = untold(events, toldUpTo)
        val worst = untold.maxWithOrNull(compareBy<Event> { severity(it) }.thenBy { doneAt(it) }) ?: return null
        // Закрытие эпизода жара бывает позже остановки модели. Если показать
        // только эпизод, сведения об остановке тоже окажутся уже прочитанными.
        val cut = if (worst.kind == Kind.ZONE) untold
            .filter { it.kind == Kind.CUT && it.cut != null }.maxByOrNull { it.at } else null
        val extra = cut?.let { " " + fact(it, time) }.orEmpty()
        val remaining = untold.size - if (cut == null) 1 else 2
        val more = if (remaining > 0) " Других событий за это время — $remaining." else ""
        val what = if (stopped(worst)) "пришлось остановиться" else "устал"
        return Tell("Телефон · ${fact(worst, time)}$extra$more", what, toldUpTo, untold.maxOf(::doneAt))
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

    private fun fact(e: Event, time: (Long) -> String): String {
        if (e.kind == Kind.CUT) {
            val reason = if (e.cutByHeat) "из-за перехода в опасную зону" else "по лимиту непрерывной работы"
            return "${time(e.at)}${details(e)}. Сторож остановил расчёт модели $reason."
        }
        val state = when (e.zone) {
            SafetyZone.CRITICAL -> "опасная зона, пришлось остановиться"
            SafetyZone.FATIGUE -> "утомление, сторож замедлял выдачу"
            else -> "нагрев"
        }
        val temp = e.maxTemp?.let { " Температура батареи доходила до ${String.format(Locale.US, "%.1f", it)}°C." } ?: ""
        val charge = e.minPercent?.let { " Минимальный заряд — $it%." } ?: ""
        return "С ${time(e.at)} по ${time(doneAt(e))} — $state.$temp$charge"
    }

    // ---- Прибор ----

    /**
     * Строка «Дом:». Печатается всегда: молчащая запись неотличима от
     * сломанной. Последнее событие словами и сколько событий за сутки.
     *
     * @param label зона по-русски — с экрана, вторая копия названий разошлась бы.
     * @param time время по-человечески — с экрана.
     */
    fun meter(
        events: List<Event>,
        now: Long,
        label: (SafetyZone) -> String,
        time: (Long) -> String,
        toldUpTo: Long? = null,
    ): String {
        val last = events.lastOrNull() ?: return "Дом: за пределами нормы не был (с тех пор, как ведётся запись)"
        val day = events.count { now - it.at < DAY_MS }
        val untold = untold(events, toldUpTo).size
        return "Дом: последнее — ${describe(last, label, time)} · за сутки событий $day · " +
            (if (untold == 0) "несказанного нет" else "не рассказано $untold")
    }

    /** Событие словами — для прибора и, позже, для рассказа. */
    fun describe(e: Event, label: (SafetyZone) -> String, time: (Long) -> String): String = when (e.kind) {
        Kind.CUT -> "сторож оборвал работу модели — " +
            (if (e.cutByHeat) "опасная зона" else "потолок непрерывной работы") + ", ${time(e.at)}${details(e)}"
        Kind.ZONE -> buildString {
            append(e.zone?.let(label) ?: "?")
            e.maxTemp?.let { append(", до ").append(String.format(Locale.US, "%.1f", it)).append("°C") }
            e.minPercent?.let { append(", заряд до ").append(it).append("%") }
            append(", ").append(time(e.at)).append(" – ")
            append(e.endedAt?.let(time) ?: "идёт сейчас")
        }
    }
}
