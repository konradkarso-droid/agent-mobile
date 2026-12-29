package com.uroboros.will.forge

import org.junit.Assert.*
import org.junit.Test

class PythonExpressionTest {
    private val xs = intArrayOf(-3, -2, 0, 3)

    @Test fun negativeOperandsAndPrecedence() {
        fun evaluate(expr: String) = ProbePlan.compute("def f(x): return $expr", xs)
        assertArrayEquals(intArrayOf(-2, -1, 0, 1), evaluate("x // 2"))
        assertArrayEquals(intArrayOf(1, 1, 0, -2), evaluate("x // -2"))
        assertArrayEquals(intArrayOf(-1, 0, 0, -1), evaluate("x % -2"))
        assertArrayEquals(intArrayOf(1, 0, 0, 1), evaluate("x % 2"))
        assertArrayEquals(intArrayOf(0, 1, 3, 5), evaluate("min(5, max(0, 3 + x * 2 // 2))"))
        assertArrayEquals(intArrayOf(8, 6, 2, 4), evaluate("abs(-(x - 1)) * 2"))
        assertArrayEquals(intArrayOf(-1, -1, 0, 1), ProbePlan.compute("fun f(x: Int) = x / 2", xs))
    }

    @Test fun typedAndHeld() {
        val plan = ProbePlan.prepare("def half(n: int) -> int:\r\n    return n // 2\r\n", "3 -> 1", "-3 -> -1")!!
        val result = plan.report(ProbePlan.compute(plan.source, plan.inputs)!!)
        assertTrue("контроль — 0/1" in result && "получено -2" in result)
    }

    @Test fun noSilentOverflow() {
        val edges = intArrayOf(Int.MIN_VALUE, Int.MAX_VALUE)
        fun evaluate(expr: String) = ProbePlan.compute("def f(x): return $expr", edges)
        assertArrayEquals(edges, evaluate("(x * x * x) // (x * x)"))
        assertNull(evaluate("x + 1"))
        assertNull(evaluate("abs(x)"))
        assertNull(evaluate("x // -1"))
        assertNull(evaluate("9".repeat(90) + " * 0"))
        assertArrayEquals(intArrayOf(0, 0), evaluate("2147483648 - 2147483648"))
    }

    @Test fun rejectsTheWholeBatch() {
        for (expr in listOf("1 // x", "x % 0", "x / 2", "x ** 2", "x + 0.1", "x + 01", "int(x)",
            "other(x)", "x.real", "x; print(1)", "x\nprint(1)", "x\n    return 2", "x if x else 1",
            "x" + "+1".repeat(80), "-".repeat(13) + "x", "max(x)", "x +", "x x", "x //")) {
            assertNull(expr, ProbePlan.compute("def f(x): return $expr", xs))
        }
        for (code in listOf("import os\ndef f(x): return x", "def f(x):\nreturn x", "def f(class): return 1",
            "def f(x,y): return x", "def abs(x): return abs(x)", "def f(abs): return abs(1)",
            "def f(x): returnx", "async def f(x): return x", "def f(x): return x\ndef g(x): return x")) {
            assertNull(code, ProbePlan.compute(code, xs))
        }
    }
}
