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
            compile = { calls++; null }, beforeCompile = { calls++; true }, repair = { calls++; "fun fixed() = 42" })
        assertEquals(0, calls)
        assertEquals(0, result.attempts)
        assertFalse(result.compiled)
        assertTrue(result.refused.single().startsWith("чек-лист не закрыт"))
    }

    @Test fun `необъявленный слой останавливает до компиляции и модели`() = runBlocking {
        var compiles = 0
        var repairs = 0
        val result = ForgeRun.run(closed, "{}", files, "broken", compile = { compiles++; null }, repair = { repairs++; "fun fixed() = 42" })
        assertEquals(0, compiles)
        assertEquals(0, repairs)
        assertTrue(result.refused.single().startsWith("слой не объявлен"))
        assertEquals(0, result.attempts)
    }

    @Test fun `цикл ловится даже если пункты закрыты`() = runBlocking {
        val md = "- [x] id:a depends:b\n- [x] id:b depends:a"
        var compiles = 0
        var repairs = 0
        val result = ForgeRun.run(md, map, files, "draft", compile = { compiles++; null }, repair = { repairs++; "fun fixed() = 42" })
        assertEquals(0, compiles)
        assertEquals(0, repairs)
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
            inputs.add(it); if (it == "fun fixed() = 42") null else log
        }, repair = { prompt ->
            repairs++
            assertTrue(prompt.contains("/tmp/Sample.kt:1:12: Unresolved reference: x"))
            assertTrue(prompt.contains("broken"))
            "fun fixed() = 42"
        })
        assertEquals(listOf("broken", "fun fixed() = 42"), inputs)
        assertEquals(1, repairs)
        assertTrue(result.compiled)
        assertEquals(2, result.attempts)
        assertEquals("fun fixed() = 42", result.draft)
        assertTrue(result.errors.isEmpty())
    }

    @Test fun `исчерпание попыток хранит последнюю ошибку и один черновик`() = runBlocking {
        var calls = 0
        var repairs = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = { calls++; log }, repair = { repairs++; "fun fixed() = missing" })
        assertEquals(ForgeRepair.MAX_ATTEMPTS, calls)
        assertEquals(calls, result.attempts)
        assertEquals(calls - 1, repairs)
        assertEquals(ForgeRun.Stop.LIMIT, result.stop)
        assertFalse(result.compiled)
        assertEquals("fun fixed() = missing", result.draft)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
    }

    @Test fun `тепловой гейт отказывает до первой компиляции`() = runBlocking {
        val result = ForgeRun.run(closed, map, files, "draft", compile = { error("compile") }, beforeCompile = { false })
        assertEquals(0, result.attempts)
        assertFalse(result.compiled)
        assertEquals(ForgeRun.Stop.COOLING, result.stop)
        assertTrue(result.stopReason!!.contains("тепловым гейтом"))
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `тепловой гейт проверяется и перед второй компиляцией`() = runBlocking {
        var calls = 0
        var checks = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = { calls++; log },
            beforeCompile = { ++checks == 1 }, repair = { "fun fixed() = 42" })
        assertEquals(1, calls)
        assertEquals(2, checks)
        assertEquals("broken", result.draft)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
        assertFalse(result.compiled)
        assertEquals(1, result.attempts)
        assertEquals(ForgeRun.Stop.COOLING, result.stop)
        assertTrue(result.draftTested)
        assertNotNull(result.stopReason)
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `неразобранный лог не становится успехом или заданием модели`() = runBlocking {
        val result = ForgeRun.run(closed, map, files, "draft", compile = { "warning: noise\nnote: message" }, repair = { error("repair") })
        assertFalse(result.compiled)
        assertEquals(1, result.attempts)
        assertTrue(result.errors.isEmpty())
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, result.stop)
        assertEquals(ForgeRun.Compilation.UNRECOGNIZED, result.compilation)
        assertNotNull(result.diagnosticLog)
        assertNotNull(result.stopReason)
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `без источника ремонта не компилируем тот же черновик снова`() = runBlocking {
        var calls = 0
        val result = ForgeRun.run(closed, map, files, "broken", compile = { calls++; log })
        assertEquals(1, calls)
        assertFalse(result.compiled)
        assertNotNull(result.stopReason)
        assertTrue(result.refused.isEmpty())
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
            compile = { if (it == "fun fixed() = 42") null else log },
            repair = { assertEquals(1, reports.last().errors.size); "fun fixed() = 42" },
            onReport = { reports.add(it) })
        assertTrue(result.compiled)
        assertTrue(reports.all { it.plan == listOf("design", "sample") })
        assertEquals(result, reports.last())
    }

    @Test fun `аномалия без редактора тоже не выглядит как успех`() = runBlocking {
        val result = ForgeRun.run(closed, map, files, "draft", compile = { "" })
        assertFalse(result.compiled)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, result.stop)
        assertEquals(ForgeRun.Compilation.UNRECOGNIZED, result.compilation)
        assertEquals(1, result.attempts)
        assertEquals("", result.diagnosticLog)
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `пустой мусор Markdown и неизменный ремонт сохраняют последний испытанный`() = runBlocking {
        val original = "fun answer() = missing"
        for (bad in listOf("", "   ", "Исправил ошибку, попробуйте снова.", "/*\nfun commentOnly() = 0\n*/", "package empty", "```kotlin\nfun answer() = 42\n```", original)) {
            var calls = 0
            val result = ForgeRun.run(closed, map, files, original, compile = { calls++; log }, repair = { bad })
            assertEquals(1, calls)
            assertEquals(ForgeRun.Stop.REPAIR_STOPPED, result.stop)
            assertEquals(original, result.draft)
            assertTrue(result.draftTested)
            assertEquals(ForgeRepair.parseErrors(log), result.errors)
        }
    }

    @Test fun `отказ инструмента на втором кандидате не перетирает испытанный черновик`() = runBlocking {
        val original = "fun answer() = missing"
        val reports = mutableListOf<ForgeRun.ForgeReport>()
        val result = ForgeRun.run(closed, map, files, original, compile = {
            if (it == original) log else throw ForgeRun.CompilerRefusal("Termux исчез")
        }, repair = { "fun answer() = 42" }, onReport = { reports.add(it) })
        assertEquals(2, result.attempts)
        assertEquals(ForgeRun.Stop.COMPILER, result.stop)
        assertEquals(ForgeRun.Compilation.REFUSED, result.compilation)
        assertEquals(original, result.draft)
        assertEquals(log, result.diagnosticLog)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
        assertTrue(reports.all { it.draft == original })
        assertTrue(result.refused.isEmpty())
    }

    @Test fun `слишком большой исходник отказывается до компиляции`() = runBlocking {
        val oversized = "я".repeat(ForgeRun.MAX_DRAFT_BYTES / 2 + 1)
        val result = ForgeRun.run(closed, map, files, oversized, compile = { error("compile") })
        assertEquals(ForgeRun.Stop.SIZE, result.stop)
        assertEquals(0, result.attempts)
        assertFalse(result.draftTested)
        assertTrue(result.draft.isEmpty())
    }

    @Test fun `слишком большой кандидат не режется и не перетирает ранее испытанный`() = runBlocking {
        val original = "fun answer() = missing"
        var calls = 0
        val result = ForgeRun.run(closed, map, files, original, compile = { calls++; log },
            repair = { "fun answer() = 42 // " + "x".repeat(ForgeRun.MAX_DRAFT_BYTES) })
        assertEquals(1, calls)
        assertEquals(ForgeRun.Stop.SIZE, result.stop)
        assertEquals(original, result.draft)
        assertEquals(ForgeRepair.parseErrors(log), result.errors)
    }

    @Test fun `реальный stderr проходит L1 насквозь без Tote`() = runBlocking {
        val stderr = javaClass.getResource("/forge/kotlinc-jvm-2.0.21.stderr")!!.readText()
        val repaired = "fun answer(): Int = 42\nfun text(): String = \"42\""
        val calls = mutableListOf<String>()
        val original = "fun answer(): Int = missing\nfun text(): String = 42\n"
        val result = ForgeRun.run(closed, map, files, original, compile = {
            calls.add(it)
            assertTrue(it == original || it == repaired)
            if (it == repaired) null else stderr
        }, repair = { prompt ->
            assertTrue(prompt.contains("ForgeProbe.kt:1:21: unresolved reference 'missing'."))
            assertTrue(prompt.contains("ForgeProbe.kt:2:22: return type mismatch:"))
            repaired
        })
        assertEquals(2, calls.size)
        assertEquals(repaired, calls.last())
        assertEquals(ForgeRun.Compilation.SUCCEEDED, result.compilation)
        assertTrue(result.compiled)
        assertTrue(result.errors.isEmpty())
    }
}
