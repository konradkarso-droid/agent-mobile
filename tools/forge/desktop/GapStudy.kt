package com.uroboros.will

import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.will.GapCycle.Curiosity
import com.uroboros.will.GapCycle.MapView
import com.uroboros.will.GapCycle.Mode
import com.uroboros.will.GapCycle.Stop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking

private class Guard : SafetyZoneSource {
    override val zone = MutableStateFlow(SafetyZone.COMFORT)
}

private suspend fun checkStops() {
    // Два бита определяют версию. В открытом наборе можно оставить один
    // либо ни одного. В резерве есть повтор разбиения и бесполезная проба.
    val view = MapView((0..3).map { listOf(it / 2, it % 2, it / 2, it % 2, 0) }, listOf("a", "b"))
    val guard = Guard()
    val both = listOf(0, 1)
    val quiet = Curiosity { _, _, _ -> error("Лишнее обращение к любопытству") }
    val silent: (Int) -> Int? = { error("Лишнее чтение") }
    suspend fun run(
        order: List<Int> = both, mode: Mode = Mode.EXPLORE, budget: Int = 3,
        energy: Int = 100, ask: Curiosity = quiet, read: (Int) -> Int? = silent,
    ) = GapCycle.run(view, order, mode, budget, guard, EnergyBudget(energy), ask, read = read)

    val one = listOf(0)
    // Общий ответ на задачу не требует разгадки всей версии.
    val ready = GapCycle.run(view, both, Mode.EXPLORE, 0, guard, resolved = { true }, read = silent)
    check(ready.stop == Stop.ANSWER && ready.used.isEmpty() && ready.left == view.versions)
    val part = GapCycle.run(view, both, Mode.EXPLORE, 1, guard,
        resolved = { left -> left.all { it < 2 } }, read = { check(it == 0); 0 })
    check(part.stop == Stop.ANSWER && part.left == listOf(0, 1) && part.used == one)
    val need = GapCycle.run(view, one, Mode.EXPLORE, 1, guard,
        resolved = { left -> left.all { it < 2 } }, read = { 1 })
    check(need.stop == Stop.LIMIT && need.left == listOf(2, 3))
    check(run(budget = 0).stop == Stop.LIMIT)
    check(run(energy = 19).stop == Stop.STOPPED)
    guard.zone.value = SafetyZone.CRITICAL
    check(run(emptyList()).stop == Stop.STOPPED)
    guard.zone.value = SafetyZone.COMFORT
    check(run(budget = 2) { 0 }.let { it.stop == Stop.UNIQUE && it.widened && it.offers == 0 })
    check(run(mode = Mode.LOCAL) { 0 }.let { it.stop == Stop.STALLED && it.used == one })
    check(run(one, budget = 1) { 0 }.let { it.stop == Stop.LIMIT && it.left.size == 2 })
    check(run(one) { null }.let { it.stop == Stop.NO_ANSWER && it.used == one && it.left.size == 4 })
    check(run(one) { 9 }.let { it.stop == Stop.CONFLICT && it.used == one })
    for (bad in listOf(null, 0, 1, 2, 4, 99)) {
        val blocked = run(one, ask = Curiosity { _, _, _ -> bad }) { check(it == 0); 0 }
        check(blocked.stop == Stop.UNKNOWN && blocked.used == one && blocked.offers == 1)
    }
    check(run(one, ask = GapCycle.byCoverage) { 0 }.let {
        it.stop == Stop.UNIQUE && it.used == listOf(0, 3) && it.offers == 1
    })
    check(run(emptyList(), Mode.ONCE, ask = GapCycle.byCoverage) { 0 }.let {
        it.stop == Stop.STALLED && it.left.size == 2 && it.offers == 1
    })
    check(run(emptyList(), ask = GapCycle.byCoverage) { 0 }.let {
        it.stop == Stop.UNIQUE && it.offers == 2 && it.used == listOf(2, 3)
    })
    val changed = run(emptyList(), ask = Curiosity { _, _, _ ->
        guard.zone.value = SafetyZone.CRITICAL
        2
    })
    check(changed.stop == Stop.STOPPED && changed.used.isEmpty())
    guard.zone.value = SafetyZone.COMFORT
    check(run(one) { guard.zone.value = SafetyZone.CRITICAL; 0 }.stop == Stop.STOPPED)
    guard.zone.value = SafetyZone.COMFORT
    check(runCatching { run(listOf(0, 0)) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { run(listOf(2)) }.exceptionOrNull() is IllegalArgumentException)
    // У создаваемой пробы нет готовой колонки. Построение запрещено
    // при полезном открытом вопросе и после исчерпания общего бюджета.
    val blank = MapView(List(2) { listOf(0) }, listOf("a"))
    val dynamic = GapCycle.run(blank, one, Mode.EXPLORE, 1, guard,
        construct = { check(it == listOf(0, 1)); listOf(0, 1) }) { check(it == 1); 1 }
    check(dynamic.stop == Stop.UNIQUE && dynamic.left == listOf(1) && blank.reserve.isEmpty())
    for (column in listOf(null, listOf(0, 0))) {
        val noGain = GapCycle.run(blank, one, Mode.EXPLORE, 1, guard,
            construct = { column }, read = silent)
        check(noGain.stop == Stop.UNKNOWN && noGain.used.isEmpty())
    }
    val hot = GapCycle.run(blank, one, Mode.EXPLORE, 1, guard,
        construct = { guard.zone.value = SafetyZone.CRITICAL; listOf(0, 1) }, read = silent)
    check(hot.stop == Stop.STOPPED && hot.used.isEmpty())
    guard.zone.value = SafetyZone.COMFORT
    val known = MapView((0..3).map { listOf(it / 2) }, listOf("a"))
    val spent = GapCycle.run(known, one, Mode.EXPLORE, 1, guard,
        construct = { error("Вопрос сверх лимита") }) { 0 }
    check(spent.stop == Stop.LIMIT && spent.offers == 0)
    // Глобальный вход даёт четыре разных ответа, локальный только два.
    val wide = MapView((0..3).map { listOf(it / 2, it) }, view.entries)
    for (mode in listOf(Mode.FLEX, Mode.WIDEN)) {
        val s = GapCycle.run(wide, both, mode, 1, guard, curiosity = quiet) { 0 }
        check(if (mode == Mode.FLEX) s.stop == Stop.UNIQUE && s.used == listOf(1)
              else s.stop == Stop.LIMIT && s.used == one)
    }
}

private fun String.numbers() = split(',').map(String::toInt)

/** В журнале только номера вопросов и оставшихся кандидатов. Ключ скрытой
 * версии и ответы контроля остаются у внешней проверки. */
fun main() = runBlocking {
    checkStops()
    val guard = Guard()
    var current: MapView? = null
    for (line in System.`in`.bufferedReader().lineSequence()) {
        val row = line.split('\t')
        when (row.first()) {
            "map" -> current = MapView(row.drop(2).map { it.numbers() }, row[1].split(','))
            "run" -> {
                val view = checkNotNull(current)
                val budget = row[1].toInt()
                val order = row[2].numbers()
                val observed = row[3].numbers()
                for (mode in Mode.values()) {
                    val s = GapCycle.run(view, order, mode, budget, guard) { observed[it] }
                    println(listOf(mode, s.stop, s.widened, s.offers, s.left.joinToString(","),
                        s.used.joinToString(",")).joinToString("\t"))
                }
            }
            else -> error("Неизвестный вид строки")
        }
    }
}
