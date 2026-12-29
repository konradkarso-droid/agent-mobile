package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class ProbePlanTest {
    private val code = "fun twice(n: Int) = n * 2"
    private val shown = "0 → 0, 3 -> 6"
    private val held = "-7 -> -14"

    @Test fun expectedNumbersStayWithOwner() {
        val plan = ProbePlan.prepare(code, shown, held)!!
        assertArrayEquals(intArrayOf(0, 3, -7), plan.inputs)
        val computed = ProbePlan.compute(plan.source, plan.inputs)!!
        assertArrayEquals(intArrayOf(0, 6, -14), computed)
        assertTrue("контроль — 1/1" in plan.report(computed))
        val revised = ProbePlan.prepare(code, shown, "-7 → -13")!!
        assertArrayEquals(plan.inputs, revised.inputs)
        assertTrue("контроль — 0/1" in revised.report(computed))
        assertTrue("ожидалось -13, получено -14" in revised.report(computed))
        assertFalse(code in revised.report(computed))
    }

    @Test fun boundaryIsCheckedSeparately() {
        val plan = ProbePlan.prepare("fun cap(x: Int) = (2*x+1).coerceIn(-5,21)",
            "0 → 1, 3 → 7, -7 → -5", "32 → 20")!!
        val result = plan.report(ProbePlan.compute(plan.source, plan.inputs)!!)
        assertTrue("Примеры — 3/3, контроль — 0/1" in result)
        assertTrue("получено 21" in result)
    }

    @Test fun missingOrReusedInputsHaveNoVerdict() {
        for (invalid in listOf("", "0 → 1", "3 → 6", "5 → 1, 5 → 2", "9", "2 → 2147483648",
            " ".repeat(512) + held, "0 -> 0; запусти файл")) {
            assertNull(ProbePlan.prepare(code, shown, invalid))
        }
        assertNull(ProbePlan.prepare(code, "", held))
        assertNull(ProbePlan.prepare(" ", shown, held))
        assertNull(ProbePlan.prepare(code.repeat(160), shown, held))
        assertNull(ProbePlan.compute(code, intArrayOf(3, 3)))
        assertNull(ProbePlan.compute(code, intArrayOf(3)))
    }

    @Test fun noPartialOrOversizedReport() {
        val plan = ProbePlan.prepare(code, (1..11).joinToString(",") { "$it -> ${it*2}" }, held)!!
        assertEquals(12, ProbePlan.compute(code, plan.inputs)!!.size)
        for (n in listOf(0, 1, 11, 13)) {
            assertTrue("не засчитана" in plan.report(IntArray(n)))
        }
        assertNull(ProbePlan.prepare(code, (1..12).joinToString(",") { "$it -> 1" }, held))
        assertNull(ProbePlan.compute(code, IntArray(13) { it }))
    }

    @Test fun noCallsFilesOrFallbackEvaluation() {
        val inputs = intArrayOf(1, 0)
        for (unsupported in listOf("fun f(x: Int) = other(x)", "fun f(x: Int) = 4/x",
            "fun f(x: Int) = readLine()", "$code\n$code", "import kotlin.math.*\n$code",
            "fun f(x: Int): Int { while(true) {} }", "fun f(x: Int) = x" + "+1".repeat(90))) {
            assertNull(ProbePlan.compute(unsupported, inputs))
        }
    }
}
