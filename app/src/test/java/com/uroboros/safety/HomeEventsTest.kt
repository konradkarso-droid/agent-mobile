package com.uroboros.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Запись «дома» ([HomeEvents]).
 *
 * ГЛАВНЫЕ ЗДЕСЬ — ПРОВЕРКИ НА МОЛЧАНИЕ: норма без эпизода не пишется, эпизод,
 * не ставший хуже, не переписывается, испорченная строка не роняет чтение.
 *
 * ЧЕГО ФАЙЛ НЕ ДОКАЗЫВАЕТ: что сторож на телефоне присылает зоны и обрывы в
 * запись (проводка ProcessObjects и LlmEngine) — это видно по строке «Дом:».
 */
class HomeEventsTest {

    private fun power(temp: Double = 30.0, percent: Int = 80) =
        PowerState(temperatureCelsius = temp, percent = percent, charging = false, temperatureKnown = true)

    private val label: (SafetyZone) -> String = { it.name.lowercase() }
    private val time: (Long) -> String = { "t$it" }

    @Test
    fun `норма без эпизода — писать нечего`() {
        assertNull(HomeEvents.withZone(emptyList(), SafetyZone.COMFORT, power(), 1))
    }

    @Test
    fun `выход из нормы открывает эпизод, возврат закрывает`() {
        val opened = HomeEvents.withZone(emptyList(), SafetyZone.WARNING, power(41.0), 10)!!
        assertEquals(1, opened.size)
        assertTrue(opened.single().open)
        val closed = HomeEvents.withZone(opened, SafetyZone.COMFORT, power(38.0), 20)!!
        assertEquals(1, closed.size)
        assertEquals(20L, closed.single().endedAt)
    }

    @Test
    fun `внутри эпизода копится худшее, лучшее его не портит`() {
        var ev = HomeEvents.withZone(emptyList(), SafetyZone.WARNING, power(41.0, 50), 10)!!
        ev = HomeEvents.withZone(ev, SafetyZone.CRITICAL, power(51.5, 40), 11)!!
        assertNull("остыл, но не до нормы — эпизод не хуже", HomeEvents.withZone(ev, SafetyZone.WARNING, power(42.0, 45), 12))
        val e = ev.single()
        assertEquals(SafetyZone.CRITICAL, e.zone)
        assertEquals(51.5, e.maxTemp!!, 0.001)
        assertEquals(40, e.minPercent)
    }

    @Test
    fun `непрочитанная температура не превращается в ноль`() {
        val unknown = PowerState(temperatureCelsius = 0.0, percent = 10, charging = false, temperatureKnown = false)
        val e = HomeEvents.withZone(emptyList(), SafetyZone.CRITICAL, unknown, 5)!!.single()
        assertNull(e.maxTemp)
        assertEquals(10, e.minPercent)
    }

    @Test
    fun `обрыв — отдельная запись, эпизод не закрывает`() {
        val opened = HomeEvents.withZone(emptyList(), SafetyZone.CRITICAL, power(51.0), 10)!!
        val cut = HomeEvents.withCut(opened, byHeat = true, at = 11)
        assertEquals(listOf(HomeEvents.Kind.ZONE, HomeEvents.Kind.CUT), cut.map { it.kind })
        assertTrue(cut.first().open)
        val closed = HomeEvents.withZone(cut, SafetyZone.COMFORT, power(), 30)!!
        assertEquals(30L, closed.first().endedAt)
    }

    @Test
    fun `хранится не больше MAX_EVENTS, старшие выпадают`() {
        var ev = emptyList<HomeEvents.Event>()
        repeat(HomeEvents.MAX_EVENTS + 5) { ev = HomeEvents.withCut(ev, false, it.toLong()) }
        assertEquals(HomeEvents.MAX_EVENTS, ev.size)
        assertEquals(5L, ev.first().at)
    }

    @Test
    fun `строка туда и обратно, испорченная — пропускается`() {
        val e = HomeEvents.Event(HomeEvents.Kind.ZONE, 1, 2, SafetyZone.FATIGUE, 46.5, 33)
        assertEquals(e, HomeEvents.decode(HomeEvents.encode(e)))
        val c = HomeEvents.Event(HomeEvents.Kind.CUT, 7, cutByHeat = true)
        assertEquals(c, HomeEvents.decode(HomeEvents.encode(c)))
        assertNull(HomeEvents.decode("мусор"))
        assertNull(HomeEvents.decode("ZONE;x;;;;;0"))
    }

    @Test
    fun `прибор — печатается и без событий`() {
        assertEquals(
            "Дом: за пределами нормы не был (с тех пор, как ведётся запись)",
            HomeEvents.meter(emptyList(), 100, label, time),
        )
    }

    @Test
    fun `прибор — последнее событие словами и счёт за сутки`() {
        val day = HomeEvents.DAY_MS
        val ev = listOf(
            HomeEvents.Event(HomeEvents.Kind.CUT, 0, cutByHeat = false),
            HomeEvents.Event(HomeEvents.Kind.ZONE, 2 * day, null, SafetyZone.CRITICAL, 51.2, 12),
        )
        assertEquals(
            "Дом: последнее — critical, до 51.2°C, заряд до 12%, t${2 * day} – идёт сейчас · за сутки событий 1 · не рассказано 1",
            HomeEvents.meter(ev, 2 * day + 5, label, time),
        )
        assertEquals(
            "сторож оборвал работу модели — потолок непрерывной работы, t0",
            HomeEvents.describe(ev.first(), label, time),
        )
    }

    // ---- Рассказ ----

    private val crit = HomeEvents.Event(HomeEvents.Kind.ZONE, 10, 20, SafetyZone.CRITICAL, 51.2, 12)
    private val warm = HomeEvents.Event(HomeEvents.Kind.ZONE, 30, 40, SafetyZone.WARNING, 41.0, null)

    @Test
    fun `нечего рассказать — пусто, всё рассказано, эпизод ещё идёт`() {
        assertNull(HomeEvents.tell(emptyList(), null, time))
        assertNull(HomeEvents.tell(listOf(crit, warm), toldUpTo = 40, time = time))
        val ongoing = HomeEvents.Event(HomeEvents.Kind.ZONE, 50, null, SafetyZone.CRITICAL, 52.0, null)
        assertNull("идущий — дело строки «о себе сейчас»", HomeEvents.tell(listOf(ongoing), null, time))
    }

    @Test
    fun `рассказ сразу и без порога — даже один нагрев — «устал»`() {
        val tell = HomeEvents.tell(listOf(warm), null, time)!!
        assertEquals("устал", tell.what)
        assertEquals("Телефон · С t30 по t40 — нагрев. Температура батареи доходила до 41.0°C.", tell.line)
    }

    @Test
    fun `о замедлении говорится только при утомлении`() {
        assertTrue("замедлял" !in HomeEvents.tell(listOf(warm), null, time)!!.line)
        val tired = HomeEvents.Event(HomeEvents.Kind.ZONE, 30, 40, SafetyZone.FATIGUE, 46.0, null)
        assertTrue("сторож замедлял выдачу" in HomeEvents.tell(listOf(tired), null, time)!!.line)
    }

    @Test
    fun `худшее — фактом, остальное — числом, заряд и температура целиком`() {
        val tell = HomeEvents.tell(listOf(crit, warm), null, time)!!
        assertEquals("пришлось остановиться", tell.what)
        assertEquals("Телефон · С t10 по t20 — опасная зона, пришлось остановиться. " +
            "Температура батареи доходила до 51.2°C. Минимальный заряд — 12%. Других событий за это время — 1.", tell.line)
        assertEquals(40L, tell.through)
    }

    @Test
    fun `сторож остановил расчёт модели — не приписывать ни человеку ни определённой задаче`() {
        val limit = HomeEvents.Event(HomeEvents.Kind.CUT, 5, cutByHeat = false)
        val critical = HomeEvents.Event(HomeEvents.Kind.CUT, 6, cutByHeat = true)
        val first = HomeEvents.tell(listOf(limit), null, time)!!
        assertEquals("устал", first.what)
        assertEquals("Телефон · t5. Сторож остановил расчёт модели по лимиту непрерывной работы.", first.line)
        val second = HomeEvents.tell(listOf(limit, critical), null, time)!!
        assertEquals("пришлось остановиться", second.what)
        assertEquals("Телефон · t6. Сторож остановил расчёт модели из-за перехода в опасную зону. " +
            "Других событий за это время — 1.", second.line)
    }

    @Test
    fun `экран и служба показывают снимок один раз и не поглощают событие во время ответа`() {
        val first = HomeEvents.tell(listOf(crit), null, time)!!
        val second = HomeEvents.tell(listOf(crit, warm), null, time)!!
        var told: Long? = null
        val rows = mutableListOf<String>()
        fun publish(tell: HomeEvents.Tell) = tell.publishIfCurrent(told, { rows += it }) { told = it }
        assertTrue(publish(first))
        assertTrue(!publish(second))
        assertEquals(20L, told)
        val next = HomeEvents.tell(listOf(crit, warm), told, time)!!
        assertTrue(publish(next))
        assertEquals(40L, told)
        assertEquals(listOf(first.line, next.line), rows)
        assertNull(HomeEvents.tell(listOf(crit, warm), told, time))
    }

    @Test
    fun `сбой добавления в ленту оставляет событие для следующего показа`() {
        val first = HomeEvents.tell(listOf(warm), null, time)!!
        var told: Long? = null
        val failed = runCatching { first.publishIfCurrent(told, { error("экран") }) { told = it } }
        assertTrue(failed.isFailure)
        assertNull(told)
    }

    @Test
    fun `рассказано — по концу эпизода, а не по началу`() {
        // Эпизод начался до рассказа, а кончился после — он ещё не рассказан.
        assertEquals(1, HomeEvents.untold(listOf(crit), toldUpTo = 15).size)
    }

    @Test
    fun `прибор называет несказанное`() {
        assertTrue(HomeEvents.meter(listOf(crit), 100, label, time).endsWith("не рассказано 1"))
        assertTrue(HomeEvents.meter(listOf(crit), 100, label, time, toldUpTo = 25).endsWith("несказанного нет"))
    }

    @Test
    fun `после перезапуска показаны работа длительность и батарея в момент обрыва`() {
        val sample = (301_999L shl 8) or HomeEvents.Work.TELEGRAM.code.toLong()
        val cut = HomeEvents.snapshot(sample, power(37.8))
        val event = HomeEvents.withCut(emptyList(), false, 9L, cut).single()
        val restored = requireNotNull(HomeEvents.decode(HomeEvents.encode(event)))
        assertEquals(event, restored)
        val line = requireNotNull(HomeEvents.tell(listOf(restored), null, time)).line
        assertEquals("Телефон · t9 · ответ в Telegram · 5 мин 1 с · батарея 37.8 °C. " +
            "Сторож остановил расчёт модели по лимиту непрерывной работы.", line)
        assertTrue("ответ в Telegram · 5 мин 1 с · батарея 37.8 °C" in HomeEvents.describe(restored, label, time))
        assertNull(HomeEvents.tell(listOf(restored), 9, time))
    }

    @Test
    fun `нет таймера или датчика — неизвестные значения не показываются`() {
        val missing = power().copy(temperatureKnown = false)
        val none = HomeEvents.snapshot(0, missing)
        assertEquals(HomeEvents.Cut(null, null, null), none)
        val events = HomeEvents.withCut(emptyList(), true, 6, none)
        assertEquals(HomeEvents.tell(HomeEvents.withCut(emptyList(), true, 6), null, time),
            HomeEvents.tell(events, null, time))
        assertNull(HomeEvents.snapshot(255, power(Double.NaN)).work)
        assertNull(HomeEvents.snapshot(255, power(Double.NaN)).temperature)
        val old = requireNotNull(HomeEvents.decode("CUT;6;;;;;1"))
        assertNull(old.cut)
        val bad = requireNotNull(HomeEvents.decode("CUT;6;;;;;1;чужая строка;-1;Infinity"))
        assertEquals(none, bad.cut)
    }

    @Test
    fun `каждая метка различима и годится для короткой остановки по нагреву`() {
        val kinds = HomeEvents.Work.values()
        assertEquals(kinds.size, kinds.map { it.code }.distinct().size)
        for (kind in kinds) {
            val cut = HomeEvents.snapshot((900L shl 8) or kind.code.toLong(), power())
            assertEquals(kind, cut.work)
            val events = HomeEvents.withCut(emptyList(), true, 6, cut)
            val line = requireNotNull(HomeEvents.tell(events, null, time)).line
            assertTrue(kind.label in line && "<1 с" in line && "опасную зону" in line)
        }
    }

    @Test
    fun `конец опасной зоны не скрывает работу остановленную в этом эпизоде`() {
        val cut = HomeEvents.Cut(HomeEvents.Work.FORGE, 42_500, 48.0)
        val events = HomeEvents.withCut(listOf(crit), true, 15, cut)
        val notice = requireNotNull(HomeEvents.tell(events, null, time))
        assertTrue("51.2°C" in notice.line)
        assertTrue("t15 · Кузница · 42 с · батарея 48.0 °C" in notice.line)
        assertTrue("Других событий" !in notice.line)
        assertNull(HomeEvents.tell(events, notice.through, time))
    }
}
