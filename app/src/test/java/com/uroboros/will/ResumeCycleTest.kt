package com.uroboros.will

import com.uroboros.memory.judge.lab.CourtBoards.Fact
import com.uroboros.safety.SafetyZone.COMFORT
import com.uroboros.safety.SafetyZone.CRITICAL
import com.uroboros.will.ResumeCycle.Device.PHONE
import com.uroboros.will.ResumeCycle.Device.SERVER
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import org.junit.Test

internal class ResumeCycleTest : NestedCourt() {
    private fun study(block: suspend (Path) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("nested-")
        try {
            block(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun cycle(dir: Path, budget: Int = 6) = ResumeCycle(dir, "may", 1, budget)

    @Test fun reloadAfterEveryWindowPreservesResultCostAndOrder() = study { root ->
        for (i in 0..63) for (cap in 0..6) {
            val answers = i.toString(2).padStart(6, '0')
            val task = Task(1, answers)
            val baseline = Session(task, cap)
            val expected = baseline.window(task, 3)
            val dir = root.resolve("$i-$cap")
            cycle(dir, cap).create(PHONE)
            val actual = mutableListOf<Int>()
            var f = cycle(dir, cap).inspect()
            while (f.active) {
                check(f.generation < 3)
                val step = cycle(dir, cap).step(PHONE, f.generation, Task(1, answers), COMFORT,
                    preview = { check(cap >= 4 && actual.size in 1..2) }, onRead = { actual.add(it) })
                f = cycle(dir, cap).inspect()
                check(f == step && f.spent == actual.size)
            }
            check(f.state == expected && actual == baseline.reads && f.spent <= cap)
            check(f.energy == baseline.energy.energy.value && f.accepted == baseline.openAnswers)
            check(runCatching { cycle(dir, cap).step(PHONE, f.generation, task, COMFORT) }.isFailure)
        }
    }

    @Test fun compareDraftWithCompletedFirstMonth() = runBlocking {
        var kept = 0
        var narrowed = 0
        var dropped = 0
        var early = 0
        var retained = 0
        var certain = 0
        var waited = 0
        for (i in 0..63) {
            val task = Task(1, i.toString(2).padStart(6, '0'))
            val snapshots = mutableListOf<Transition>()
            val session = Session(task, 6, preview = { snapshots += it })
            val stop = session.window(task, 1)
            check(session.reads == listOf(0, 2) && snapshots.size == 2)
            val (draft, final) = snapshots
            check(draft.nextReady == 1 && draft.firstLeft == 1)
            check(draft.patterns.containsAll(final.patterns))
            check((stop == State.LOCAL_FAILURE) == final.patterns.isEmpty())
            check(final.patterns.size in checkNotNull(draft.range) && draft.shared.isEmpty())
            if (draft.guaranteed) {
                check(stop == State.NEXT_MONTH)
                certain++
            } else if (stop == State.NEXT_MONTH) waited++
            early += draft.patterns.size
            retained += final.patterns.size
            when {
                final.patterns.isEmpty() -> dropped++
                final.patterns == draft.patterns -> kept++
                else -> narrowed++
            }
        }
        check(kept == 16 && narrowed == 32 && dropped == 16)
        check(early == 160 && retained == 80)
        check(certain == 32 && waited == 16)
    }

    @Test fun draftCanFadeInBothDirectionsAndRejectsControl() {
        val a = Fact(0, true, "a")
        val b = Fact(2, false, "b")
        val partial = transition(listOf(a))
        check(partial == transition(listOf(a, a)))
        check(partial.range == 1..2)
        check(transition(listOf(a.copy(yes = false))).range == 0..2)
        check(transition(listOf(a, b)) == Transition(0, 2, setOf("10"), 1..1, setOf("10")))
        check(transition(listOf(a)).nextReady == 1)
        check(transition(emptyList()) == Transition(2, 0, emptySet(), null, emptySet()))
        check(transition(listOf(a, a.copy(yes = false))).patterns.isEmpty())
        check(runCatching { transition(listOf(a.copy(probe = 4))) }.isFailure)
    }

    @Test fun staleOrConcurrentCallerCannotSpendOrResume() = study { root ->
        val dir = root.resolve("cycle")
        val task = Task(1, "111111")
        val c = cycle(dir)
        c.create(PHONE, 37)
        c.step(PHONE, 0, task, COMFORT, onRead = {
            check(runCatching { cycle(dir).inspect() }.isFailure)
        })
        val before = c.inspect()
        check(before.energy == 37 && before.spent == 2)
        check(runCatching { c.create(PHONE) }.isFailure)
        check(runCatching { c.step(PHONE, 0, task, COMFORT) }.isFailure)
        check(runCatching { c.step(SERVER, 1, task, COMFORT) }.isFailure)
        check(runCatching { c.step(PHONE, 1, Task(2, task.answers), COMFORT) }.isFailure)
        check(runCatching { c.step(PHONE, 1, Task(1, task.answers, "other"), COMFORT) }.isFailure)
        check(runCatching { ResumeCycle(dir, "other", 1, 6).inspect() }.isFailure)
        check(runCatching { ResumeCycle(dir, "may", 2, 6).inspect() }.isFailure)
        check(runCatching { cycle(dir, 5).inspect() }.isFailure)
        check(before == c.inspect())
        c.release(PHONE, 1, SERVER)
        check(runCatching { c.step(PHONE, 2, task, COMFORT) }.isFailure)
        val stopped = cycle(dir).step(SERVER, 2, task, CRITICAL)
        check(stopped.state == State.STOPPED && stopped.spent == 2 && stopped.energy == 37)
    }

    @Test fun uncertainActionAndBrokenRecordNeverRestart() = study { root ->
        val dir = root.resolve("cycle")
        val task = Task(1, "010101")
        cycle(dir).create(PHONE)
        var calls = 0
        val attempt = runCatching {
            cycle(dir).step(PHONE, 0, task, COMFORT, onRead = {
                if (++calls == 2) error("обрыв")
            })
        }
        check(attempt.isFailure && calls == 2 && cycle(dir).inspect().busy)
        check(runCatching { cycle(dir).step(PHONE, 0, task, COMFORT) }.isFailure)
        check(runCatching { cycle(dir).release(PHONE, 0, SERVER) }.isFailure)
        val file = dir.resolve("cycle")
        val bytes = Files.readAllBytes(file)
        bytes[bytes.lastIndex] = 'x'.code.toByte()
        Files.write(file, bytes)
        check(runCatching { cycle(dir).step(PHONE, 0, task, COMFORT) }.isFailure)
        Files.write(file, bytes.copyOf(8))
        check(runCatching { cycle(dir).inspect() }.isFailure)
        Files.delete(file)
        check(runCatching { cycle(dir).step(PHONE, 0, task, COMFORT) }.isFailure)
        check(!Files.exists(file))
    }

    @Test fun unknownFutureCannotBlockTheFirstMonthOrChangeItsDraft() = study { root ->
        val c = cycle(root.resolve("unknown"))
        c.create(PHONE)
        val drafts = mutableListOf<Transition>()
        val first = c.step(PHONE, 0, Task(1, "1?0???"), COMFORT, preview = { drafts += it })
        check(first.state == State.NEXT_MONTH && first.spent == 2 && first.accepted == "10")
        check(drafts.first().guaranteed && drafts.last().shared == setOf("10"))
    }

    @Test fun energyAndControlStaySeparateFromTheDraft() = study { root ->
        val low = cycle(root.resolve("low"))
        low.create(PHONE, 10)
        val stopped = low.step(PHONE, 0, Task(1, "111111"), COMFORT)
        check(stopped.state == State.STOPPED && stopped.spent == 0)
        val files = listOf("111111", "111100").map { bits ->
            val dir = root.resolve(bits)
            val c = cycle(dir)
            c.create(PHONE)
            for (step in 0..1) c.step(PHONE, step, Task(1, bits), COMFORT)
            check(c.inspect().state == State.CONTROL)
            Files.readAllBytes(dir.resolve("cycle"))
        }
        check(files[0].contentEquals(files[1]))
    }
}
