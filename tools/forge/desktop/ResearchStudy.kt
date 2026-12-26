package com.uroboros.will

import com.uroboros.memory.judge.lab.CourtBoards
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking

private fun String.ints() = split(',').map(String::toInt)

private fun ask(line: String): String {
    println(line)
    return checkNotNull(readLine())
}

private suspend fun trial(fields: List<String>) {
    val guard = object : SafetyZoneSource {
        override val zone = MutableStateFlow(SafetyZone.COMFORT)
    }
    val view = GapCycle.MapView(fields.drop(3).map { it.ints() }, fields[1].split(','))
    check(view.reserve.isEmpty())
    val state = GapCycle.run(view, fields[2].ints(), GapCycle.Mode.EXPLORE, 4, guard,
        construct = { left ->
            ask("build\t" + left.joinToString(",")).takeUnless { it == "-" }?.ints()
        },
        read = { index -> ask("read\t$index").toIntOrNull() },
    )
    println(listOf("done", state.stop, state.left.joinToString(","), state.used.size).joinToString("\t"))
}

/** Каждое целочисленное наблюдение представлено вопросами о равенстве.
 * Открытые ответы относятся к одному источнику. Закрытое показание
 * принимается лишь после независимого повторения выбора доской А. */
private fun review(fields: List<String>) {
    val observed = fields[1]
    require(observed.all { it == '0' || it == '1' })
    val size = observed.length
    val versions = fields.drop(2).mapIndexed { i, s ->
        require(s.length == size + 1)
        CourtBoards.Version(i.toString(), s)
    }
    val open = observed.mapIndexed { i, bit -> CourtBoards.Fact(i, bit == '1', "поиск") }
    val probes = observed.indices.toList()
    val selection = CourtBoards.examine(versions, probes, open)
    if (selection.stop != CourtBoards.Stop.NO_CONTROL) {
        println("stop\t${selection.stop}")
        return
    }
    val reply = ask("selected\t${selection.remaining.single()}")
    val control = when (reply) {
        "0", "1" -> listOf(CourtBoards.Fact(size, reply == "1", "сверка"))
        else -> emptyList()
    }
    val result = CourtBoards.examine(versions, probes, open, control)
    println("stop\t${result.stop}")
}

fun main() = runBlocking {
    while (true) {
        val fields = (readLine() ?: break).split('\t')
        when (fields.first()) {
            "trial" -> trial(fields)
            "calendar" -> calendarStudy(fields[1].toBooleanStrict())
            "court" -> review(fields)
            else -> error("Неизвестный запрос стенда")
        }
    }
}
