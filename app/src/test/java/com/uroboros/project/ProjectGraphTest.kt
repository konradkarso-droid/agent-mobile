package com.uroboros.project

import com.uroboros.memory.*
import com.uroboros.util.LexemeSpectrum
import com.uroboros.will.CompileResult
import com.uroboros.will.forge.ForgeRun
import com.uroboros.will.forge.ForgeWiring
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProjectGraphTest {
    @Test fun seatsKeepEvidenceWithinTheOriginalByteLimit() {
        val root = file("Math.kt", "sum", "Math", "one")
        val callers = (1..5).map { file("Caller$it.kt", "call", "Caller$it", "a",
            listOf(ProjectGraph.Site("sum", "Math", 1))) }
        // Тест проверяет отказ через промежуточную функцию. Совпадения имени
        // тестового файла и имени исходника для этой связи нет.
        val test = file("app/src/test/java/EdgeTest.kt", "edge", "EdgeTest", "t",
            listOf(ProjectGraph.Site("call", "Caller2", 2), ProjectGraph.Site("assertNull", "", 2)))
        val g = ProjectGraph("agent", "two", listOf(root) + callers + test)
        val impact = g.impact(g.find("Math.sum").single())
        val context = ProjectContext(listOf(impact))
        val history = setOf("Caller3.kt", "Missing.kt")
        val expected = impact.steps.map { it.origin.file.path }.distinct()
        val actual = ProjectStudy.answer(g, request, history = listOf(history))
        assertEquals(expected.toSet(), actual.forecast!!.expected)
        val line = actual.text.lines().last()
        assertTrue(line, line.contains("Caller3.kt") && line.contains("EdgeTest.kt") && !line.contains("Missing.kt"))
        // Одинаковый сигнал опыта и разный порядок в графе.
        var ordinary = 0
        var selected = 0
        var trials = 0
        fun permute(prefix: List<String>, left: List<String>) {
            if (left.isNotEmpty()) {
                for (path in left) permute(prefix + path, left - path)
                return
            }
            val ranked = prefix.sortedByDescending { it in history }
            val before = ranked.take(4)
            val after = context.select(ranked, 4, history)
            assertTrue(after.size <= before.size)
            assertEquals(after.distinct(), after)
            assertTrue(ProjectContext.names(after).toByteArray().size <= ProjectContext.names(before).toByteArray().size)
            assertEquals("Caller3.kt", after.first())
            if (test.path in before) ordinary++
            if (test.path in after) selected++
            trials++
        }
        permute(emptyList(), expected)
        assertEquals(720, trials)
        assertEquals(432, ordinary)
        assertEquals(720, selected)
    }

    @Test fun missedTestNeedsACurrentPathAndCannotOverrideAmbiguity() {
        val root = file("Math.kt", "sum", "Math", "x")
        val via = file("Main.kt", "pass", "Main", "main", listOf(ProjectGraph.Site("sum", "Math", 1)))
        fun test(name: String, calls: List<ProjectGraph.Site>) =
            file("app/src/test/java/${name}Test.kt", "test", name, name, calls)
        val direct = test("Direct", listOf(ProjectGraph.Site("sum", "Math", 1)))
        val edge = test("Edge", listOf(ProjectGraph.Site("pass", "Main", 2)))
        val stale = test("Old", emptyList())
        val broken = test("Broken", listOf(ProjectGraph.Site("sum", "Math", 2))).copy(errors = listOf(1))
        val g = ProjectGraph("agent", "two", listOf(root, via, direct, edge, stale, broken))
        val paths = g.files.map { it.path }
        val missed = setOf(edge.path, stale.path, broken.path)
        fun order(graph: ProjectGraph, outside: Set<String>) = ProjectContext(listOf(
            graph.impact(graph.find("Math.sum").single()))).testOrder(paths, outside)
        assertEquals(listOf(direct.path, edge.path), order(g, emptySet()))
        assertEquals(listOf(edge.path, direct.path), order(g, missed))
        val ambiguous = ProjectGraph("agent", "two", g.files + via.copy(path = "Other.kt"))
        assertEquals(listOf(direct.path), order(ambiguous, missed))
        val damaged = ProjectGraph("agent", "two", g.files - via + via.copy(errors = listOf(2)))
        assertEquals(listOf(direct.path), order(damaged, missed))
    }

    @Test fun overlongTestDoesNotDisplaceTaskOrForceExtraBytes() {
        val root = file("Math.kt", "sum", "Math", "one")
        val callers = (1..5).map { file("A$it.kt", "call", "A$it", "a",
            listOf(ProjectGraph.Site("sum", "Math", 1))) }
        val tooLong = file("app/src/test/java/ПроверкаДлиныTest.kt", "test", "Other", "t",
            listOf(ProjectGraph.Site("sum", "Math", 1)))
        val g = ProjectGraph("agent", "one", listOf(root) + callers + tooLong)
        val context = ProjectContext(listOf(g.impact(g.find("Math.sum").single())))
        val paths = (callers + tooLong).map { it.path }
        assertEquals(emptyList<String>(), context.select(paths, 0))
        assertEquals(paths.take(4), context.select(paths, 4))
        assertEquals(paths.take(1), context.select(paths, 1))
    }

    @Test fun doNotSplitTiesToFillThreeSeats() {
        val trainer = LexemeSpectrum.Trainer()
        listOf("a","a","b","b","c","d").forEach { trainer.accept(listOf("fun",it)) }
        val p = trainer.snapshot().predict(LexemeSpectrum.START,"fun")
        assertNull(p.expected)
        assertTrue(p.shortlist(1).isEmpty())
        assertEquals(listOf("a","b"), p.shortlist(3).map { it.token })
        assertEquals(4,p.shortlist(4).size)
    }
    @Test fun projectedRouteNotAPlanOrExecution() = runBlocking {
        val lookup = "Подбери функции Kotlin из Source в Target"
        assertEquals(ProjectGraph.Route("Source","Target"),ProjectGraph.route(lookup))
        assertEquals(ProjectGraph.Route("Source","Target"),ProjectGraph.route("Как в Kotlin получить Source → Target?"))
        assertEquals(ProjectGraph.Route("String","List<String>"),ProjectGraph.route("Подбери функции Kotlin из String в List<String>"))
        assertNull(ProjectGraph.route("Исправь функции Kotlin из Source в Target"))
        assertNull(ProjectGraph.route("Как добраться из Madrid в Paris?"))
        val source = KotlinTree.read("app/src/main/java/T.kt", """
            fun constant(): Target = Target()
            private fun hidden(x: Source): Target = Target()
            suspend fun load(x: Source): Target = Target()
            fun <T> convert(x: T): Target = Target()
            fun parse(x: Source): Middle = Middle()
            fun finish(x: Middle): Target = Target()
            class Excluded { fun other(x: Source): Target = Target() }
        """.trimIndent())
        val rows = KotlinTree.routeContracts(source)
        assertEquals(listOf("constant","parse","finish"), rows.map { it.name })
        assertTrue(KotlinTree.routeContracts(source.copy(errors=listOf(1))).isEmpty())
        assertTrue(KotlinTree.routeContracts(source.copy(path="app/src/test/java/T.kt")).isEmpty())
        val bytes = ByteArrayOutputStream().also { GraphSnapshot.writeRoutes("one",rows,it) }.toByteArray()
        val db = Store()
        val reader = ProjectReader({error("snapshot")},db,routes = { bytes.inputStream() }) { true }
        val answer = reader.answer(lookup)
        assertTrue(answer, answer.contains("1. parse") && answer.contains("2. finish") && !answer.contains("constant"))
        assertTrue(reader.answer("Подбери функции Kotlin из Unknown в Target").contains("не найдено"))
        assertTrue(reader.answer("Подбери функции Kotlin из Target в Target").contains("уже дан"))
        assertTrue(db.forecasts.isEmpty() && db.repairs.isEmpty())
        assertTrue(runCatching { GraphSnapshot.readRoutes(bytes.copyOf(bytes.size-5).inputStream()) }.isFailure)
    }
    @Test fun typedReceiverIsEvidenceNotNameGuess() {
        val service = KotlinTree.read("Service.kt","class Reader { fun answer(): Int = 1 }")
        val holder = KotlinTree.read("Holder.kt","object Objects { class Held(val reader: Reader) }")
        fun inspect(arg: String = "", duplicate: Boolean = false): List<ProjectGraph.Link> {
            val ui = KotlinTree.read("Screen.kt","class Screen { lateinit var state: Objects.Held\nfun show($arg): Int = state.reader.answer() }")
            val sources = listOf(service,holder,ui)
            assertTrue(sources.all { it.errors.isEmpty() })
            val fields = sources.flatMap { it.fields } + if (duplicate) holder.fields else emptyList()
            val files = KotlinTree.bind(sources.map { with(KotlinTree) { it.fileNode() } },fields)
            val g = GraphSnapshot.read(bytes(ProjectGraph("sample","1",files)).inputStream())
            return g.impact(g.find("Reader.answer").single()).steps
        }
        val evidence = inspect().single().site.via!!
        assertTrue(evidence.contains("Objects.Held") && evidence.contains("Holder.kt:1"))
        assertTrue(inspect("state: Another").isEmpty())
        assertTrue(inspect(duplicate=true).isEmpty())
    }
    @Test fun localNameKeepsAnUnambiguousFieldPathOnlyInsideItsBlock() {
        val members = KotlinTree.read("Types.kt", """
            class Reader { fun ask() = 1 }
            class Task(val dialogue: Reader)
            class Held(val task: Task)
        """.trimIndent())
        fun inspect(body: String, parameters: String = ""): List<ProjectGraph.Link> {
            val ui = KotlinTree.read("Screen.kt", """
                class Screen(val state: Held) {
                    fun show($parameters) {
                        $body
                    }
                }
            """.trimIndent())
            val sources = listOf(members, ui)
            assertTrue(sources.toString(), sources.all { it.errors.isEmpty() })
            val nodes = KotlinTree.bind(sources.map { with(KotlinTree) { it.fileNode() } },
                sources.flatMap { it.fields })
            val graph = GraphSnapshot.read(bytes(ProjectGraph("sample", "1", nodes)).inputStream())
            return graph.impact(graph.find("Reader.ask").single(), 1).steps
        }
        val call = "task.dialogue.ask()"
        val trace = inspect("val task = state.task\nrun { $call }").single().site.via!!
        assertTrue("state → Held" in trace && "task → Task" in trace && "dialogue → Reader" in trace)
        assertEquals(trace, inspect("val q = state.task.dialogue\nq.ask()").single().site.via)
        assertTrue(inspect("val task = state.task\n$call", "state: Other").isEmpty())
        assertTrue(inspect("val task = state.task\nrun { val task = other()\n$call }").isEmpty())
        assertTrue(inspect("run { val task = state.task }\n$call").isEmpty())
        assertTrue(inspect("$call\nval task = state.task").isEmpty())
        assertTrue(inspect("var task = state.task\n$call").isEmpty())
        assertTrue(inspect("val task = state.task()\n$call").isEmpty())
        assertTrue(inspect("val task = state.missing\n$call").isEmpty())
        assertTrue(inspect("val it = state.task\nitems.forEach { it.dialogue.ask() }").isEmpty())
        assertTrue(inspect("val task = state.task\nitems.forEach { task -> $call }").isEmpty())
    }

    @Test fun originAndQuestionMatter() {
        assertNull(ProjectGraph.question("Где зеркало в ванной?"))
        assertEquals(listOf("MirrorChecker.check"), ProjectGraph.question("Где в твоём коде зеркало сверяет прогноз?"))
        assertEquals(listOf("GateWho.of"), ProjectGraph.question("Как работают врата в твоём проекте?"))
        assertEquals(listOf("DolmenCircle.seat"), ProjectGraph.question("Где в коде круг дольменов?"))
        val g = graph("one")
        val many = (1..80).map { file("Caller$it.kt","call","Caller$it","a",
            listOf(ProjectGraph.Site("sum","Math",1))) }
        val mixed = ProjectGraph("agent","1", many + g.files,mapOf("Math.sum" to listOf("plan.md:7")))
        val copy = GraphSnapshot.read(bytes(mixed).inputStream())
        val result = copy.impact(copy.find("Math.sum").single(),limit=3)
        assertTrue(result.limited)
        assertEquals(1,result.steps.count { it.origin.file.test })
        assertEquals(2,result.steps.count { !it.origin.file.test })
        assertTrue(copy.describe(result.target,result).contains("plan.md:7"))
    }

    @Test fun frozenDictionary() = runBlocking {
        val src = KotlinTree.read("A.kt","fun secretName(): Int = 777")
        val trainer = com.uroboros.util.LexemeSpectrum.Trainer()
        trainer.accept(src.units.single())
        val model = trainer.snapshot()
        val out = ByteArrayOutputStream()
        GraphSnapshot.writeSpectrum(model,out)
        val restored = GraphSnapshot.readSpectrum(out.toByteArray().inputStream())
        assertEquals(model.contexts(),restored.contexts())
        assertFalse(restored.lexemes().any { "secretName" in it.token || "777" in it.token })
        val reader = ProjectReader({ error("snapshot") },Store(),{out.toByteArray().inputStream()}) { true }
        val query = "Разбери Kotlin\nfun other(): Int = 1"
        val answer = reader.answer(query)
        assertTrue(answer,answer.contains("разошлось 0"))
        assertEquals(answer,reader.answer(query))
    }
    @Test fun localComparisonDoesNotTouchHistory() = runBlocking {
        val db = Store()
        val reader = ProjectReader({ error("Не нужен снимок") }, db) { true }
        val text = "Сравни две функции Kotlin\nfun sum(a: Int,b: Int): Int = a+b\nfun join(a: String,b: String): String = a+b"
        assertTrue(ProjectGraph.accepts(text))
        assertFalse(ProjectGraph.accepts("Исправь и сравни Kotlin\nfun f() = 0"))
        assertFalse(ProjectGraph.accepts("Как работает Google.com?"))
        val result = reader.answer(text)
        assertTrue(result, result.contains("Формы тел: совпадают"))
        assertTrue(result.contains("выхода: различаются"))
        assertTrue(reader.answer("Разбери Kotlin\nfun fail(a: ").contains("Частичный"))
        assertTrue(reader.answer("Разбери Kotlin\n" + "я".repeat(3001)).contains("6000"))
        assertTrue(db.forecasts.isEmpty() && db.repairs.isEmpty())
    }
    private val request = "Что затронет изменение Math.sum?"
    private fun file(path: String, name: String, owner: String, digest: String,
                     calls: List<ProjectGraph.Site> = emptyList(), output: String? = "Int") =
        ProjectGraph.FileNode(path, digest, emptyList(), emptyList(), listOf(
            ProjectGraph.Node(owner, name, 1, 0, listOf("Int", "Int"), null, output, "add",
                digest, false, calls)))
    private fun graph(rev: String, changed: Boolean = false): ProjectGraph {
        val hash = if (changed) "new" else "old"
        return ProjectGraph("agent", rev, listOf(
            file("Math.kt", "sum", "Math", hash),
            file("A.kt", "count", "A", hash, listOf(ProjectGraph.Site("sum", "Math", 8))),
            file("B.kt", "display", "B", "b", listOf(ProjectGraph.Site("count", "A", 9))),
            file("Extra.kt", "something", "Extra", hash),
            file("app/src/test/java/T.kt", "test", "T", "c", listOf(ProjectGraph.Site("sum", "Math", 9)))))
    }

    private fun bytes(g: ProjectGraph) = ByteArrayOutputStream().also { GraphSnapshot.write(g, it) }.toByteArray()

    @Test fun recognition() {
        assertEquals(listOf("Math.sum"), ProjectGraph.question(request))
        assertEquals(listOf("TextFold.fold","ErrorSignature.of"),
            ProjectGraph.question("Сравни TextFold.fold и ErrorSignature.of"))
        assertNull(ProjectGraph.question("Исправь Math.sum и покажи результат"))
        assertNull(ProjectGraph.question("Посмотри https://github.com/Test.foo"))
        assertNull(ProjectGraph.question("Как приготовить рис?"))
        assertNull(ProjectGraph.question("Где MainActivity.kt?"))
    }
    @Test fun snapshotIntegrity() {
        val g = graph("one")
        val b = bytes(g)
        assertEquals(g.files, GraphSnapshot.read(b.inputStream()).files)
        assertTrue(runCatching { GraphSnapshot.read(b.copyOf(b.size - 6).inputStream()) }.isFailure)
        assertTrue(runCatching { ProjectGraph("x","y",g.files+g.files) }.isFailure)
    }
    @Test fun separateAxes() {
        val g = graph("one")
        val a = g.find("Math.sum").single()
        val b = g.find("A.count").single()
        val c = b.copy(node=b.node.copy(output="String"))
        assertEquals(true,g.compare(a,c).sameShape)
        assertEquals(false,g.compare(a,c).sameContract)
        assertNull(g.compare(a,b.copy(node=b.node.copy(output=null))).sameContract)
        assertTrue(ProjectStudy.answer(g,"Сравни A.count и Math.sum").text.contains("Эквивалентность поведения не установлена"))
    }
    @Test fun limitedCycleAndAmbiguity() {
        val base = graph("a")
        val g = ProjectGraph("x","one",base.files + file("Other.kt","sum","Math","other"))
        assertNull(ProjectStudy.answer(g,request).forecast)
        assertTrue(g.impact(g.find("Math.sum").first()).steps.isEmpty())
        assertTrue(base.impact(base.find("Math.sum").single(),limit=1).limited)
        val cycle = ProjectGraph("x","y",listOf(
            file("A.kt","a","A","x", listOf(ProjectGraph.Site("b","B",2))),
            file("B.kt","b","B","y", listOf(ProjectGraph.Site("a","A",2)))))
        assertEquals(2,cycle.impact(cycle.find("A.a").single(),8).steps.size)
    }
    @Test fun noSilentInference() {
        val g = graph("one")
        val old = ProjectStudy.answer(g,request).forecast!!
        assertEquals(setOf("A.kt","B.kt","app/src/test/java/T.kt"),old.expected)
        assertNull(ProjectStudy.assess(old, graph("one",true)))
        assertNull(ProjectStudy.assess(old, graph("two")))
        val next = ProjectStudy.assess(old,graph("two",true))!!
        assertEquals(setOf("A.kt"),next.hit)
        assertEquals(setOf("Extra.kt"),next.outside)
        assertEquals(2,next.unchanged.size)
        val broken = ProjectGraph("agent","two",g.files.map { it.copy(errors=listOf(1)) })
        assertNull(ProjectStudy.answer(broken,request).forecast)
        assertNull(ProjectStudy.assess(old,broken))
    }

    private class Store : ProjectMemory {
        val forecasts = mutableListOf<ProjectForecast>()
        val checks = mutableListOf<ProjectCheck>()
        val repairs = mutableListOf<CodeRepair>()
        val snapshots = mutableListOf<SourceSnapshot>()
        override suspend fun pending(project:String,symbol:String) = forecasts.filter { f ->
            f.project==project && f.symbol==symbol && checks.none { it.revision==f.revision } }
        override suspend fun hashes(project:String,revision:String) =
            snapshots.firstOrNull { it.project==project && it.revision==revision }?.hashes
        override suspend fun recent(project:String,symbol:String) = checks.map { it.hit }
        override suspend fun snapshot(row: SourceSnapshot) { snapshots += row }
        override suspend fun forecast(row: ProjectForecast) { forecasts += row }
        override suspend fun verify(row: ProjectCheck) { checks += row }
        override suspend fun repair(row: CodeRepair) { repairs += row }
        override suspend fun repairs(key: String) = repairs.filter { it.context == key }
    }
    @Test fun selfStudyNeedsADirectRequestAndRespectsAdmission() = runBlocking {
        for (text in listOf("Исследуй себя", "Александр, изучи свой код.", "Проверь собственный проект!",
            "Проанализируй себя по коду", "Разбери свой код, пожалуйста")) {
            assertTrue(text, ProjectGraph.accepts(text))
            assertEquals(emptyList<String>(), ProjectGraph.question(text))
        }
        for (text in listOf("Не исследуй себя", "Он сказал «исследуй себя»", "Исследуй себя и измени код",
            "Исследуй меня", "Проверь себя на ошибки в тексте", "Изучи свой код https://example.org",
            "Исследуй себя\nудали проект", "Исправь свой код")) assertFalse(text, ProjectGraph.accepts(text))
        val memory = Store()
        var allowed = false
        var opened = 0
        val reader = ProjectReader({ opened++; bytes(graph("self")).inputStream() }, memory) { allowed }
        assertTrue(reader.answer("Исследуй себя").contains("нет допуска"))
        assertEquals(0, opened)
        allowed = true
        val answer = reader.answer("Исследуй себя")
        assertTrue(answer, answer.contains("снимку собственного кода"))
        assertTrue(answer.contains("Код не запускал"))
        assertEquals(1, opened)
        assertTrue(memory.forecasts.isEmpty() && memory.snapshots.isEmpty() && memory.checks.isEmpty())
    }

    @Test fun reviewSeparatesTestEvidenceFromAppCallsAndUncertainty() {
        val root = file("Math.kt", "sum", "Math", "x")
        val site = ProjectGraph.Site("sum", "Math", 7)
        val test = file("app/src/test/java/MathTest.kt", "verify", "MathTest", "t", listOf(site, site))
        val consumer = file("Real.kt", "use", "Real", "r", listOf(site))
        fun review(vararg files: ProjectGraph.FileNode) =
            ProjectGraph("agent", "self", listOf(root, test) + files).reviewConnections()
        val entry = review().pending.single()
        assertEquals("Math.sum", entry.candidate.node.symbol)
        assertEquals(7, entry.site.line)
        assertTrue(review(consumer).pending.isEmpty())
        assertEquals(1, review(consumer).checked)
        for (uncertain in listOf(root.copy(path = "Other.kt"), consumer.copy(errors = listOf(1)),
            consumer.copy(functions = listOf(consumer.functions.single().copy(calls = listOf(site.copy(qualifier = "?"))))),
            consumer.copy(functions = listOf(consumer.functions.single().copy(calls = List(49) { site }))))) {
            val result = review(uncertain)
            assertEquals(1, result.skipped)
            assertTrue(result.pending.isEmpty())
        }
        assertTrue(ProjectGraph("agent", "self", listOf(root)).reviewConnections().pending.isEmpty())
    }

    @Test fun referenceIsNeitherADirectCallNorEvidenceOfAMissingConnection() {
        val root = file("Math.kt", "sum", "Math", "x")
        val test = file("app/src/test/java/MathTest.kt", "verify", "MathTest", "t",
            listOf(ProjectGraph.Site("sum", "Math", 7)))
        val source = KotlinTree.read("Use.kt", """
            val callback = Math::sum
            fun take() = ::other
            val note = "::text"
            // ::comment
        """.trimIndent())
        val consumer = with(KotlinTree) { source.fileNode() }
        assertEquals(setOf("sum", "other"), consumer.references)
        val g = ProjectGraph("agent", "self", listOf(root, test, consumer))
        val copy = GraphSnapshot.read(bytes(g).inputStream())
        val result = copy.reviewConnections()
        assertTrue(result.pending.isEmpty())
        assertEquals(1, result.referenced)
        assertTrue(copy.impact(copy.find("Math.sum").single()).steps.single().origin.file.test)
        val testOnly = test.copy(references = setOf("sum"))
        assertEquals(1, ProjectGraph("agent", "self", listOf(root, testOnly)).reviewConnections().pending.size)
    }

    @Test fun forecastIsWriteOnceAndNoModel() = runBlocking {
        var g = graph("one")
        var allowed = false
        var opened = 0
        val memory = Store()
        val reader = ProjectReader({ opened++; bytes(g).inputStream() }, memory) { allowed }
        assertTrue(reader.answer(request).contains("нет допуска"))
        assertEquals(0,opened)
        allowed = true
        reader.answer("Кто вызывает Math.sum?")
        assertTrue(memory.forecasts.isEmpty())
        repeat(2) { reader.answer(request) }
        assertEquals(1,memory.forecasts.size)
        g = graph("two",true)
        val result = reader.answer(request)
        assertTrue(result,result.contains("совпало 1"))
        assertTrue(result.contains("Сначала показаны ранее совпадавшие соседи"))
        assertEquals(2,memory.forecasts.size)
        assertEquals(1,memory.checks.size)
    }
    @Test fun nativeKotlin() {
        val code = "// Я 🪨\nobject A { fun sum(a: Int, b: Int): Int = a + b }"
        val parsed = KotlinTree.read("A.kt",code)
        assertTrue(parsed.errors.isEmpty())
        val f = parsed.functions.single()
        assertEquals("A",f.contract.owner)
        assertEquals("Int",f.contract.output)
        assertEquals(listOf("Int","Int"),f.contract.parameters.map { it.type })
        assertEquals("fun sum(a: Int, b: Int): Int = a + b",code.substring(f.contract.start,f.contract.end))
        assertTrue(KotlinTree.read("Bad.kt","fun sum(a: Int = ").errors.isNotEmpty())
        assertTrue(KotlinTree.read("Missing.kt","fun answer(): Int = missing").errors.isEmpty())
        val join = KotlinTree.read("Join.kt","fun join(x: String, y: String): String = x + y").functions.single()
        assertEquals(f.shape,join.shape)
        assertTrue(KotlinTree.read("S.kt","fun x() = \"fakeCall()\" /* fakeCall() */").functions.single().sites.isEmpty())
    }
    @Test fun repairIsEvidenceOfCompilationOnly() = runBlocking {
        val db = Store()
        val bad = "fun answer(): Int = missing"
        val good = "fun answer(): Int = 42"
        val failed = CompileResult.CompileFailure("", "S.kt:1:21: error: unresolved reference 'missing'.",1)
        val prompts = mutableListOf<String>()
        suspend fun run(second: CompileResult): ForgeRun.ForgeReport {
            val wiring = ForgeWiring({ if (it==bad) failed else second },
                { prompt,_ -> prompts += prompt; good }).apply { newStudy = { RepairStudy(db) { true } } }
            return wiring.run("- [x] id:a","{}",emptyList(),bad,"",{true})
        }
        assertTrue(run(CompileResult.Success("")).compiled)
        assertEquals(ForgeRun.Stop.NO_DIAGNOSTICS,run(CompileResult.CompileFailure("","warning: x",1)).stop)
        assertEquals(1,db.repairs.size)
        assertNull(db.repairs.single().behavior)
        assertFalse(prompts.first().contains("Сходные ремонты"))
        assertTrue(prompts.last().contains("Сходные ремонты"))
        assertEquals(ForgeRun.Stop.LIMIT,run(failed).stop)
        assertEquals(listOf(true,false),db.repairs.map { it.compiled })
    }

    @Test fun testProposalRequiresBothPathsAndIsWithdrawnWhenTheTestChanges() = runBlocking {
        val target = file("Check.kt", "inspect", "Check", "body")
        val proxy = file("Check.kt", "accept", "Check", "helper",
            listOf(ProjectGraph.Site("inspect", "", 4))).functions.single().copy(start = 4)
        val pair = target.copy(functions = target.functions + proxy)
        val test = file("app/src/test/java/CheckTest.kt", "ok", "CheckTest", "test",
            listOf(ProjectGraph.Site("accept", "Check", 12)))
        val site = ProjectGraph.Site("inspect", "Check", 34)
        val app = file("App.kt", "run", "App", "app", listOf(site))
        fun suggest(vararg files: ProjectGraph.FileNode) =
            ProjectStudy.testChange(ProjectGraph("agent", "v", files.toList()), "Check", "inspect")
        val change = requireNotNull(suggest(pair, test, app))
        assertTrue("CheckTest.kt:12" in change.detail && "App.kt:34" in change.detail)
        assertNull(suggest(pair, test))
        assertNull(suggest(pair, app))
        assertNull(suggest(pair, test, app.copy(errors = listOf(1))))
        assertNull(suggest(pair, test, app, target.copy(path = "Other.kt")))
        assertNull(suggest(pair, test.copy(functions = listOf(test.functions.single().copy(
            calls = test.functions.single().calls + site))), app))
        var allowed = true
        var opened = 0
        val reader = ProjectReader({ opened++; bytes(ProjectGraph("agent", "v", listOf(pair, test, app))).inputStream() },
            Store()) { allowed }
        repeat(2) { assertEquals(change, reader.testChange("Check", "inspect")) }
        allowed = false
        assertTrue(runCatching { reader.testChange("Check", "inspect") }.isFailure)
        assertEquals(1, opened)
    }
}
