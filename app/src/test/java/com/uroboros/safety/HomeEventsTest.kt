package com.uroboros.safety

import com.uroboros.initiative.HomeSource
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
            HomeSource(emptyList(), label, time).line(100),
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
            "Дом: последнее — critical, до 51.2°C, заряд до 12%, t${2 * day} – идёт сейчас · за сутки событий 1",
            HomeSource(ev, label, time).line(2 * day + 5),
        )
        assertEquals(
            "сторож оборвал работу модели — потолок непрерывной работы, t0",
            HomeEvents.describe(ev.first(), label, time),
        )
    }

    private val crit = HomeEvents.Event(HomeEvents.Kind.ZONE, 10, 20, SafetyZone.CRITICAL, 51.2, 12)
    private val warm = HomeEvents.Event(HomeEvents.Kind.ZONE, 30, 40, SafetyZone.WARNING, 41.0, null)

    @Test
    fun `история только для прибора — все эпизоды от нового к старому`() {
        val events = mutableListOf(crit, warm, warm.copy(at = 50, endedAt = 60, zone = SafetyZone.FATIGUE))
        val snapshot = HomeSource(events, label, time)
        events.clear()
        assertTrue(snapshot.hasEvents)
        assertTrue("не рассказано" !in snapshot.line(100))
        val rows = snapshot.history().split("\n\n")
        assertEquals(3, rows.size)
        assertTrue("сторож замедлял выдачу" in rows.first())
        assertTrue("замедлял" !in rows[1] && "41.0°C" in rows[1])
        assertTrue("51.2°C" in rows.last() && "12%" in rows.last())
        assertEquals(snapshot.history(), rows.joinToString("\n\n"))
    }

    @Test
    fun `дом не источник инициативы и не создаёт строку переписки`() {
        val home = HomeSource(listOf(crit, warm), label, time)
        assertTrue(!com.uroboros.initiative.InitiativeSource::class.java.isInstance(home))
        assertTrue("Телефон ·" !in home.history())
        val empty = HomeSource(emptyList(), label, time)
        assertTrue(!empty.hasEvents && empty.history().isEmpty())
    }

    @Test
    fun `история ограничена последними событиями и включает открытый эпизод`() {
        val events = (1..50).map { warm.copy(at = it.toLong(), endedAt = null) }
        val lines = HomeSource(events, label, time).history().split("\n\n")
        assertEquals(HomeEvents.MAX_EVENTS, lines.size)
        assertTrue("t50 – идёт сейчас" in lines.first())
    }

    @Test
    fun `после перезапуска показаны работа длительность и батарея в момент обрыва`() {
        val sample = (301_999L shl 8) or HomeEvents.Work.TELEGRAM.code.toLong()
        val cut = HomeEvents.snapshot(sample, power(37.8))
        val event = HomeEvents.withCut(emptyList(), false, 9L, cut).single()
        val restored = requireNotNull(HomeEvents.decode(HomeEvents.encode(event)))
        assertEquals(event, restored)
        val line = HomeSource(listOf(restored), label, time).history()
        assertTrue("ответ в Telegram · 5 мин 1 с · батарея 37.8 °C" in line)
        assertTrue("потолок непрерывной работы" in line)
    }

    @Test
    fun `нет таймера или датчика — неизвестные значения не показываются`() {
        val missing = power().copy(temperatureKnown = false)
        val none = HomeEvents.snapshot(0, missing)
        assertEquals(HomeEvents.Cut(null, null, null), none)
        val events = HomeEvents.withCut(emptyList(), true, 6, none)
        assertEquals(HomeSource(HomeEvents.withCut(emptyList(), true, 6), label, time).history(),
            HomeSource(events, label, time).history())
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
            val line = HomeSource(events, label, time).history()
            assertTrue(kind.label in line && "<1 с" in line && "опасная зона" in line)
        }
    }

    @Test
    fun `конец опасной зоны не скрывает работу остановленную в этом эпизоде`() {
        val cut = HomeEvents.Cut(HomeEvents.Work.FORGE, 42_500, 48.0)
        val events = HomeEvents.withCut(listOf(crit), true, 15, cut)
        val history = HomeSource(events, label, time).history()
        assertTrue("51.2°C" in history)
        assertTrue("t15 · Кузница · 42 с · батарея 48.0 °C" in history)
    }
}
