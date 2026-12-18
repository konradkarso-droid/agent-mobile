package com.uroboros.will.forge

import com.uroboros.util.EnvironmentNoise
import com.uroboros.will.CompileResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Пин разбора ЖИВОГО лога Termux (arm64, Kotlin 2.5.0, JRE 21),
 * переданного владельцем из терминала 18.12.2026. Константы ниже перенесены
 * дословно из предоставленной фикстуры; не пересняты в нашей JVM-сессии.
 *
 * Старая ставка «e: путь:стр:кол» не распознала бы ошибку K2. При ненулевом
 * exit пустой разбор — аномалия, не основание объявлять успех (п.5).
 *
 * Граница (п.8): статичный тест пинует разбор зафиксированного текста.
 * Сам он не обнаружит смену формата установленного kotlinc. Для этого нужны
 * новый живой лог и тест; неизвестный формат в прогоне даёт громкую аномалию.
 * Вывод может включать несколько терминальных вызовов, не выдаём его за
 * один callback Android-компилятора или измерение всего конвейера.
 */
class KotlincLogFixturesTest {

    /** Дословно из предоставленной фикстуры: шум + info + ошибка вызова + ошибка компиляции + контекст. */
    private val realErrLog = """
        Failed to load native library:jansi-2.4.0-56674759fa524c52-libjansi.so. osinfo: Linux/arm64
        java.lang.UnsatisfiedLinkError: /data/data/com.termux/files/usr/tmp/jansi-2.4.0-56674759fa524c52-libjansi.so: dlopen failed: library "libc.so.6" not found: needed by /data/data/com.termux/files/usr/tmp/jansi-2.4.0-56674759fa524c52-libjansi.so in namespace (default)
        info: kotlinc-jvm 2.5.0 (JRE 21.0.13.1)
        error: no source files
        error: source file or directory not found: /tmp/bad.kt
        bad.kt:1:21: error: initializer type mismatch: expected 'Int', actual 'String'.
        fun main(){val x:Int="s"}
                             ^
    """.trimIndent()

    /** Лог ТОЛЬКО с шумом и ошибками вызова, без строки компиляции. */
    private val noiseOnlyLog = """
        Failed to load native library:jansi-2.4.0-1190a4893201775f-libjansi.so. osinfo: Linux/arm64
        java.lang.UnsatisfiedLinkError: dlopen failed: library "libc.so.6" not found
        info: kotlinc-jvm 2.5.0 (JRE 21.0.13.1)
        error: no source files
    """.trimIndent()

    @Test
    fun `на живом логе найдена ровно одна ошибка компиляции, в K2-формате`() {
        val errs = ForgeRepair.parseErrors(realErrLog)
        assertEquals(1, errs.size)
        assertEquals("bad.kt", errs[0].file)
        assertEquals(1, errs[0].line)
        assertEquals(21, errs[0].col)
        assertEquals("initializer type mismatch: expected 'Int', actual 'String'.", errs[0].message)
    }

    @Test
    fun `шум загрузки и ошибки вызова НЕ считаются ошибками компиляции`() {
        val errs = ForgeRepair.parseErrors(realErrLog)
        assertTrue(errs.none { it.message.contains("jansi") })
        assertTrue(errs.none { it.message.contains("libc.so.6") })
        assertTrue(errs.none { it.message.contains("no source files") })
        assertTrue(errs.none { it.message.contains("not found") })
    }

    @Test
    fun `контекст-строки исходник и каретка не ломают разбор`() {
        assertEquals(1, ForgeRepair.parseErrors(realErrLog).size)
    }

    @Test
    fun `шум-only лог даёт пустой разбор и при неуспехе аномалию`() {
        val errs = ForgeRepair.parseErrors(noiseOnlyLog)
        assertTrue(errs.isEmpty())
        assertTrue(ForgeRepair.isAnomaly(exitCode = 1, errors = errs))
        assertFalse(ForgeRepair.isAnomaly(exitCode = 0, errors = emptyList()))
        assertFalse(ForgeRepair.isAnomaly(exitCode = 1, errors = ForgeRepair.parseErrors(realErrLog)))
    }

    @Test
    fun `очистка Termux не съедает настоящую диагностику рядом с jansi`() {
        val cleaned = EnvironmentNoise.strip(realErrLog)
        assertFalse(EnvironmentNoise.isInfrastructureFailure(cleaned))
        assertEquals(ForgeRepair.parseErrors(realErrLog), ForgeRepair.parseErrors(cleaned))
        assertTrue(ForgeRepair.parseErrors(EnvironmentNoise.strip(noiseOnlyLog)).isEmpty())
    }

    @Test
    fun `L1 разбирает сырой живой лог не удаляя шум из показания`() = runBlocking {
        var compiles = 0
        val original = "fun main(){val x:Int=\"s\"}"
        val report = ForgeRun.run("- [x] id:a", "{}", emptyList(), original,
            compile = { compiles++; realErrLog })
        assertEquals(1, compiles)
        assertFalse(report.compiled)
        assertEquals(ForgeRun.Stop.REPAIR_DISABLED, report.stop)
        assertEquals(1, report.errors.size)
        assertEquals("bad.kt", report.errors.single().file)
        assertEquals(21, report.errors.single().col)
        assertEquals(original, report.draft)
        assertTrue(report.draftTested)
        assertEquals(realErrLog, report.diagnosticLog)
    }

    @Test
    fun `сбой вызова Termux проходит через L2 как аномалия без модели`() = runBlocking {
        var compiles = 0
        var repairs = 0
        val original = "fun main(){val x:Int=\"s\"}"
        val cleaned = EnvironmentNoise.strip(noiseOnlyLog)
        val wiring = ForgeWiring(
            { compiles++; CompileResult.CompileFailure("", cleaned, 1) },
            { _, _ -> repairs++; "fun main(){}" },
        )
        val report = wiring.run("- [x] id:a", "{}", emptyList(), original, "", { true })
        assertEquals(1, compiles)
        assertEquals(0, repairs)
        assertFalse(report.compiled)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, report.stop)
        assertEquals(ForgeRun.Compilation.UNRECOGNIZED, report.compilation)
        assertEquals(original, report.draft)
        assertFalse(report.draftTested)
        assertEquals(cleaned, report.diagnosticLog)
        assertTrue(report.errors.isEmpty())
        assertTrue(report.refused.isEmpty())
    }

    @Test
    fun `аномалия второго вызова не выдаёт неисследованный кандидат за испытанный`() = runBlocking {
        val original = "fun main(){val x:Int=\"s\"}"
        val repaired = "fun main(){val x:Int=1}"
        val cleanError = EnvironmentNoise.strip(realErrLog)
        val cleanNoise = EnvironmentNoise.strip(noiseOnlyLog)
        var calls = 0
        val report = ForgeRun.run("- [x] id:a", "{}", emptyList(), original,
            compile = { if (++calls == 1) cleanError else cleanNoise },
            repair = { repaired })
        assertEquals(2, calls)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS, report.stop)
        assertFalse(report.compiled)
        assertTrue(report.draftTested)
        assertEquals(original, report.draft)
        assertEquals(ForgeRepair.parseErrors(cleanError), report.errors)
        assertEquals(cleanNoise, report.diagnosticLog)
    }

    @Test
    fun `целевой ремонт K2 получает позицию но не шум или ошибки вызова`() = runBlocking {
        var compiles = 0
        var repairs = 0
        val repaired = "fun main(){val x:Int=1}"
        val wiring = ForgeWiring(
            { draft ->
                if (++compiles == 1) CompileResult.CompileFailure("", EnvironmentNoise.strip(realErrLog), 1)
                else {
                    assertEquals(repaired, draft)
                    // Успех от шва определяется нулевым exit, не текстом stdout.
                    CompileResult.Success("warning: test")
                }
            },
            { prompt, _ ->
                repairs++
                assertTrue(prompt.contains("bad.kt:1:21: initializer type mismatch"))
                assertFalse(prompt.contains("jansi"))
                assertFalse(prompt.contains("no source files"))
                assertFalse(prompt.contains("source file or directory not found"))
                repaired
            },
        )
        val report = wiring.run("- [x] id:a", "{}", emptyList(), "fun main(){val x:Int=\"s\"}", "", { true })
        assertEquals(2, compiles)
        assertEquals(1, repairs)
        assertEquals(repaired, report.draft)
        assertTrue(report.compiled)
        assertTrue(report.errors.isEmpty())
    }
}
