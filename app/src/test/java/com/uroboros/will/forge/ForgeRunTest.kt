package com.uroboros.will.forge

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ForgeRunTest {
    private val map = "{\"will/forge/Sample.kt\":\"L1\"}"
    private val files = listOf("app/src/main/java/com/uroboros/will/forge/Sample.kt")
    private val log = "e: /tmp/Sample.kt:1:12 Unresolved reference: x"
    private val closed = "- [x] id:sample gate:human evidence:ok"

    @Test fun `незакрытый пункт останавливает все дорогие шаги`() = runBlocking {
        var calls = 0
        val result = ForgeRun.run("- [ ] id:sample gate:human", map, files, "broken",
            compile = { calls++; null }, beforeCompile = { calls++; true }, repair = { calls++; "fixed" })
        assertEquals(0, calls)
        assertEquals(0, result.attempts)
        assertFalse(result.compiled)
        assertTrue(result.refused.single().startsWith("чек-лист не закрыт"))
    }

    @Test fun `необъявленный слой останавливает до компиляции и модели`() = runBlocking {
        val result = ForgeRun.run(closed, "{}", files, "broken", compile = { error("compile") }, repair = { error("repair") })
        assertTrue(result.refused.single().startsWith("слой не объявлен"))
        assertEquals(0, result.attempts)
    }

    @Test fun `цикл ловится даже если пункты закрыты`() = runBlocking {
        val md = "- [x] id:a depends:b\n- [x] id:b depends:a"
        val result = ForgeRun.run(md, map, files, "draft", compile = { error("compile") })
        assertTrue("цикл в зависимостях" in result.refused)
        assertTrue(result.plan.isEmpty())
        assertEquals(0, result.attempts)
    }

    @Test fun `план топологический а не порядок строк`() = runBlocking {
        val md = "- [x] id:c depends:b\n- [x] id:b depends:a\n- [x] id:a"
        val result = ForgeRun.run(md, map, files, "ok", compile = { null })
        assertEquals(listOf("a", "b", "c"), result.plan)
        assertTrue(result.compiled)
    }

    @Test fun `успех первой компиляции не вызывает ремонт`() = runBlocking {
        var calls = 0
        val result = ForgeRun.run(closed, map, files, "ok", compile = { calls++; null }, repair = { error("repair") })
        assertEquals(1, calls)
        assertEquals(1, result.attempts)
        assertTrue(result.compiled)
        assertTrue(result.refused.isEmpty())
        assertTrue(result.errors.isEmpty())
        assertEquals("ok", result.draft)
    }

    @Test fun `после ремонта компилируется заменённый черновик а не текст промпта`() = runBlocking {
        val inputs = mutableListOf<String>()
        var repairs = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = {
            inputs.add(it); if (it == "fixed") null else log
        }, repair = { prompt ->
            repairs++
            assertTrue(prompt.contains("/tmp/Sample.kt:1: Unresolved reference: x"))
            assertTrue(prompt.contains("broken"))
            "fixed"
        })
        assertEquals(listOf("broken", "fixed"), inputs)
        assertEquals(1, repairs)
        assertTrue(result.compiled)
        assertEquals(2, result.attempts)
        assertEquals("fixed", result.draft)
        assertTrue(result.errors.isEmpty())
    }

    @Test fun `исчерпание попыток хранит последнюю ошибку и один черновик`() = runBlocking {
        var calls = 0
        var repairs = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = { calls++; log }, repair = { repairs++; "still broken" })
        assertEquals(ForgeRepair.MAX_ATTEMPTS, calls)
        assertEquals(calls, result.attempts)
        assertEquals(calls - 1, repairs)
        assertFalse(result.compiled)
        assertEquals("still broken", result.draft)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
    }

    @Test fun `тепловой гейт отказывает до первой компиляции`() = runBlocking {
        val result = ForgeRun.run(closed, map, files, "draft", compile = { error("compile") }, beforeCompile = { false })
        assertEquals(0, result.attempts)
        assertFalse(result.compiled)
        assertTrue(result.refused.single().contains("тепловым гейтом"))
    }

    @Test fun `тепловой гейт проверяется и перед второй компиляцией`() = runBlocking {
        var calls = 0
        var checks = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = { calls++; log },
            beforeCompile = { ++checks == 1 }, repair = { "fixed" })
        assertEquals(1, calls)
        assertEquals(2, checks)
        assertFalse(result.compiled)
        assertEquals(1, result.attempts)
        assertTrue(result.refused.isNotEmpty())
    }

    @Test fun `неразобранный лог не становится успехом или заданием модели`() = runBlocking {
        val result = ForgeRun.run(closed, map, files, "draft", compile = { "warning: noise" }, repair = { error("repair") })
        assertFalse(result.compiled)
        assertEquals(1, result.attempts)
        assertTrue(result.errors.isEmpty())
        assertTrue(result.refused.isNotEmpty())
    }

    @Test fun `без источника ремонта не компилируем тот же черновик снова`() = runBlocking {
        var calls = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = { calls++; log })
        assertEquals(1, calls)
        assertFalse(result.compiled)
        assertTrue(result.refused.isNotEmpty())
        assertEquals("broken", result.draft)
    }

    @Test fun `null от ремонта сохраняет ошибки и исходный черновик`() = runBlocking {
        val result = ForgeRun.run(closed, map, files, "broken", compile = { yield(); log },
            repair = { yield(); null })
        assertEquals(1, result.attempts)
        assertEquals(ForgeRun.Stop.REPAIR_STOPPED, result.stop)
        assertEquals("broken", result.draft)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
        assertFalse(result.compiled)
    }

    @Test fun `наблюдение получает ошибки до ремонта и рассчитанный порядок`() = runBlocking {
        val reports = mutableListOf<ForgeRun.ForgeReport>()
        val design = "- [x] id:sample depends:design\n- [x] id:design"
        val result = ForgeRun.run(design, map, files, "broken",
            compile = { if (it == "fixed") null else log },
            repair = { assertEquals(1, reports.last().errors.size); "fixed" },
            onReport = { reports.add(it) })
        assertTrue(result.compiled)
        assertTrue(reports.all { it.plan == listOf("design", "sample") })
        assertEquals(result, reports.last())
    }
}
