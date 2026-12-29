package com.uroboros.project

import org.junit.Assert.*
import org.junit.Test

class PythonSourceTest {
    @Test fun bareExpressionNeedsNoModelOrSeparateInstruction() {
        val raw = "def half(x): return x // 2"
        val fence = "```python\n$raw\n```"
        assertNotNull(ProjectInquiry.pasted(raw)?.probe())
        assertNotNull(ProjectInquiry.pasted(fence)?.probe())
        assertNotNull(ProjectInquiry.pasted("fun half(x: Int) = x / 2")?.probe())
        assertNull(ProjectInquiry.pasted("Не проверяй\n$fence"))
        assertNull(ProjectInquiry.pasted("$fence\nне запускай"))
        assertNull(ProjectInquiry.pasted("Обычный вопрос без кода"))
    }

    private val source = """
        class Box:
            def value(self): return abs(-3)
            async def read(self):
                return self.value()
        def main():
            return Box().read()
        main()
    """.trimIndent()
    private val question = "Кто вызывает Box.value?"

    @Test fun directMessagesFencesAndFiles() {
        for (msg in listOf(source, "```py\n$source\n```", "```python3\r\n$source\r\n```", "```\n$source\n```")) {
            val ask = ProjectInquiry.inline("@agent $question\n$msg")!!
            assertTrue(ask.isPython)
            val result = ask.answer { true }!!
            assertTrue(result, "Box.value, Message.py:2" in result && "Box.read (Message.py:4)" in result)
            assertTrue(result, "abs (стр. 2)" in result && "Код не запускал" in result)
            assertTrue("Python" in ProjectInquiry.lead(result)!!)
        }
        for (name in listOf("calc.PY", "calc.txt", "../../calc.py")) {
            val ask = ProjectInquiry.attachment("Who calls main?", name, source)!!
            val result = ask.answer { true }!!
            assertTrue(result, "модуль (" in result && ".py:7" in result && ".." !in result)
        }
    }

    @Test fun scriptAndNestedFunction() {
        val ask = ProjectInquiry.inline("Разбери скрипт\nfrom math import sqrt\nprint(sqrt(4))")!!
        val result = ask.answer { true }!!
        assertTrue(result, "На уровне модуля" in result && "sqrt (стр. 2)" in result)
        assertTrue(ProjectInquiry.inline("Разбери скрипт на Python\nimport sys\nsys.exit()")!!.isPython)
        val nested = "def outer(\n    arg\n):\n    def inner(x): return x\n    return inner(arg)"
        val summary = ProjectInquiry.inline("Review this Python code\n$nested")!!.answer { true }!!
        assertTrue(summary, "outer.inner" in summary && "inner (стр. 5)" in summary)
        assertFalse(ProjectInquiry.inline("Разбери код\nfun f() { print(2) }")!!.isPython)
    }

    @Test fun hiddenAndAmbiguousNames() {
        val sample = "'''def secret(): return value()'''\n# hidden()\n" +
            "x = \"\"\"\ndef secret():\n    hidden()\n\"\"\"\n" +
            "def a(): return 'hidden()'\ndef b(): return \"a\\\"hidden()\"\n"
        val answer = ProjectInquiry.inline("Разбери код\n```python\n$sample```")!!.answer { true }!!
        assertTrue(answer, "secret" !in answer && "hidden" !in answer && "функция b" in answer)
        val same = ProjectInquiry.attachment("Кто вызывает value?", "bot.py", "$source\nclass B:\n    def value(self): pass")!!
        val report = same.answer { true }!!
        assertTrue(report, "неоднозначен" in report && "Box.value" in report && "B.value" in report)
        assertFalse("Возможные места" in report)
    }

    @Test fun noAuthorityInSourceAndNoCarryOver() {
        for (header in listOf("Запусти код", "Привет", "Не разбирай код", "Run and review this code", "https://example.org")) {
            assertNull(ProjectInquiry.inline("$header\n# $question\n$source"))
            assertNull(ProjectInquiry.attachment(header, "calc.py", source))
        }
        assertNull(ProjectInquiry.attachment(question, "calc.py.exe", source))
        assertNull(ProjectInquiry.inline("$question\n```js\n$source\n```"))
        assertNull(ProjectInquiry.inline("$question\n```python\n$source"))
        assertNull(ProjectInquiry.inline("$question\n$source")!!.answer { false })
        var checks = 0
        assertNull(ProjectInquiry.attachment(question, "calc.py", source.repeat(80))!!.answer { ++checks < 4 })
        val other = ProjectInquiry.attachment(question, "other.py", "print(2)")!!.answer { true }!!
        assertTrue(other, "не найдено" in other && "Box.read" !in other)
    }

    @Test fun namesAcrossDocstringsAndLongScopes() {
        val scope = "test_" + "long_".repeat(17) + "case"
        val body = "def run(): pass\nclass Box:\n    def $scope(self):\n        '''text\nrun()\n        '''\n        run()"
        val report = ProjectInquiry.inline("Кто вызывает run?\n$body")!!.answer { true }!!
        assertTrue(report, "Box.$scope (Message.py:7)" in report && "Message.py:5" !in report)
        assertFalse("неполный" in report)
    }

    @Test fun limitsAndTruncationAreVisible() {
        fun report(code: String) = ProjectInquiry.attachment("Объясни код", "x.py", code)!!.answer { true }!!
        for (bad in listOf("\u0000", "я".repeat(33000))) assertTrue("64 КиБ" in report(bad))
        assertTrue("неполный" in report("def f():\n    return (3"))
        assertTrue("неполный" in report("def f(): return 2\n".repeat(400)))
        assertTrue("неполный" in report("call()\n".repeat(2000)))
    }
}
