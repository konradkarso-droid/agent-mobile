package com.uroboros.will

import com.uroboros.safety.SafetyZone.COMFORT
import com.uroboros.will.NestedCourt.State
import com.uroboros.will.NestedCourt.Task
import com.uroboros.will.ResumeCycle.Device.PHONE
import com.uroboros.will.ResumeCycle.Device.SERVER
import java.nio.file.Paths
import kotlinx.coroutines.runBlocking

/** Один вызов — один процесс стенда с заранее известным источником. */
fun main(args: Array<String>) = runBlocking {
    val cycle = ResumeCycle(Paths.get(args[0]), "month-study", 1, 6)
    val task = Task(1, "110000", "month-study")
    val reads = mutableListOf<Int>()
    val step = args[1]
    val expected = when (step) {
        "start" -> {
            cycle.create(PHONE, 37)
            cycle.step(PHONE, 0, task, COMFORT, onRead = { reads += it })
            listOf(0, 2)
        }
        "resume" -> {
            cycle.step(PHONE, 1, task, COMFORT, onRead = { reads += it })
            listOf(1, 3)
        }
        "release" -> {
            cycle.release(PHONE, 2, SERVER)
            emptyList()
        }
        "old" -> {
            check(runCatching { cycle.step(PHONE, 3, task, COMFORT, onRead = { reads += it }) }.isFailure)
            check(cycle.inspect().owner == SERVER)
            emptyList()
        }
        "control", "local" -> {
            val server = step == "control"
            val f = cycle.step(if (server) SERVER else PHONE, if (server) 3 else 2, task, COMFORT,
                onRead = { reads += it })
            check(f.state == State.FIT && f.spent == 6)
            listOf(4, 5)
        }
        "done" -> {
            val f = cycle.inspect()
            check(f.state == State.FIT && f.spent == 6)
            check(runCatching { cycle.step(f.owner, f.generation, task, COMFORT, onRead = { reads += it }) }.isFailure)
            emptyList()
        }
        else -> error("Неизвестный шаг")
    }
    val f = cycle.inspect()
    check(reads == expected && f.energy == 37 && !f.busy)
    println("$step: ${f.owner} ${f.state} ${f.spent}/6 energy=${f.energy} reads=$reads")
}
