package com.uroboros.project

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class TestAnalogyTest {
    private val sourceCode = "object Original { fun clean(x: String): String = x.trim() }"
    private val localCode = "object UserBox { fun strip(y: String): String = y.trim() }"
    private fun example(name: String, assertion: String) =
        "class SampleTest { fun spaces() { $assertion(\"a\", $name(\" a \")) } }"

    private fun graph(code: String = sourceCode, test: String = example("Original.clean", "assertEquals"),
                      extra: String? = null): ProjectGraph {
        fun file(path: String, text: String) = with(KotlinTree) { read(path, text).fileNode() }
        val files = listOfNotNull(file("Original.kt", code), file("app/src/test/Sample.kt", test),
            extra?.let { file("Extra.kt", it) })
        return ProjectGraph("agent", "a".repeat(40), files)
    }

    private fun open(source: ProjectGraph = graph()) =
        ByteArrayOutputStream().also { GraphSnapshot.write(source, it) }.toByteArray().inputStream()

    private fun local(code: String = localCode, assertion: String? = "assertEquals"): LocalProject {
        val p = LocalProject("dir") { true }
        p.index {
            listOfNotNull(LocalProject.Source("UserBox.kt") { code.byteInputStream() },
                assertion?.let { LocalProject.Source("src/test/Local.kt") {
                    example("UserBox.strip", it).byteInputStream()
                } })
        }
        return p
    }

    @Test fun oneInspectionIncludesTestAndRespectsRevocationAndCache() {
        val project = local()
        val target = project.find("strip").single()
        val summary = project.describe(target)
        val read = project.inspectFunction(target) { open() }
        assertTrue(read.startsWith(summary))
        assertTrue(read.contains("assertEquals"))
        assertEquals(read, project.inspectFunction(target) { error("Повторное открытие") })
        val missing = local()
        assertTrue(missing.inspectFunction(missing.find("strip").single()) {
            throw java.io.IOException()
        }.contains("Не удалось"))
        project.revoke()
        assertThrows(IllegalStateException::class.java) {
            project.inspectFunction(target) { error("Доступ отозван") }
        }
    }

    @Test fun forecastIsFixedBeforeCheckingTarget() {
        val answers = listOf("assertEquals", "assertNotEquals", null).map {
            val p = local(assertion = it)
            p.compareTest(p.find("strip").single()) { open() }
        }
        assertTrue(answers.all { "Original.clean" in it && "app/src/test/Sample.kt" in it })
        assertEquals(1, answers.map { it.lineSequence().first { s -> s.startsWith("Прогноз") } }.distinct().size)
        assertTrue(answers[0], "Совпало" in answers[0] && "src/test/Local.kt" in answers[0])
        assertTrue(answers[1], "другая проверка" in answers[1])
        assertTrue(answers[2], "неизвестен" in answers[2])
    }

    @Test fun noTransferForClonesAmbiguityOrOnlySameName() {
        for (src in listOf(graph(localCode, example("UserBox.strip", "assertEquals")),
            graph(sourceCode.replace("trim()", "lowercase()")),
            graph(extra = sourceCode.replace("Original", "Other")),
            graph(test = example("Original.clean", "log")),
            graph(test = example("Original.clean", "assertEquals") + "\n" +
                example("Original.clean", "assertNotEquals").replace("SampleTest", "OtherTest")))) {
            val p = local()
            assertTrue("нет однозначного" in p.compareTest(p.find("strip").single()) { open(src) })
        }
    }

    @Test fun sameTestFileIsNotNewEvidence() {
        val p = local()
        val src = graph("object UserBox { fun strip(x: String): String = x.trim() }",
            example("UserBox.strip", "assertEquals"))
        val result = p.compareTest(p.find("strip").single()) { open(src) }
        assertTrue(result, "неизвестен" in result)
    }

    @Test fun copiedTestBodyInDifferentFileIsStillNotEvidence() {
        val p = local()
        val src = graph("object UserBox { fun strip(x: String): String = x.trim() }",
            "// different file\n" + example("UserBox.strip", "assertEquals"))
        assertTrue("неизвестен" in p.compareTest(p.find("strip").single()) { open(src) })
    }

    @Test fun localCounterexampleBecomesASecondPredictionOnlyInsideThisSession() {
        val p = LocalProject("dir") { true }
        p.index {
            listOf("Left", "Right").flatMap { owner ->
                listOf(LocalProject.Source("$owner.kt") { localCode.replace("UserBox", owner).byteInputStream() },
                    LocalProject.Source("src/test/${owner}Test.kt") {
                        example("$owner.strip", "assertNotEquals").replace("SampleTest", owner + "Test").byteInputStream()
                    })
            }
        }
        val first = p.compareTest(p.find("Left.strip").single()) { open() }
        val second = p.compareTest(p.find("Right.strip").single()) { open() }
        assertTrue(first, "другая проверка" in first && "Местный вариант" !in first)
        assertTrue(second, "у Left.strip" in second && "Местный вариант повторился" in second)
        val clean = local()
        assertFalse("у Left.strip" in clean.compareTest(clean.find("strip").single()) { open() })
    }

    @Test fun noReadingBeforeScopeChecksAndAfterRevoke() {
        val p = local()
        val ref = p.find("strip").single()
        assertThrows(IllegalArgumentException::class.java) {
            p.compareTest(ref.copy(revision = "old")) { error("чтение") }
        }
        val first = p.compareTest(ref) { open() }
        assertEquals(first, p.compareTest(ref) { error("повтор") })
        p.revoke()
        assertThrows(IllegalStateException::class.java) {
            p.compareTest(ref) { throw AssertionError() }
        }
    }

    @Test fun revokeWhileOpeningClosesStreamAndStopsBeforeParsing() {
        val p = local()
        var closed = false
        assertThrows(IllegalStateException::class.java) {
            p.compareTest(p.find("strip").single()) {
                p.revoke()
                object : java.io.InputStream() {
                    override fun read(): Int = throw AssertionError()
                    override fun close() { closed = true }
                }
            }
        }
        assertTrue(closed)
    }

    @Test fun inferredTypeDoesNotOpenSource() {
        val p = local(localCode.replace("): String", ")"))
        val answer = p.compareTest(p.find("strip").single()) { error("чтение") }
        assertTrue("явными типами" in answer)
    }
}
