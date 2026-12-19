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
}
