import com.uroboros.project.*
import java.io.File
import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.FragmentContracts

fun main(args: Array<String>) {
    require(args.size == 2)
    val roots = listOf("app/src/main/java", "app/src/test/java", "app/src/androidTest/java")
    val trainer = LexemeSpectrum.Trainer()
    val fields = mutableListOf<KotlinTree.Field>()
    val routes = mutableListOf<FragmentContracts.Contract>()
    val holdout = mutableListOf<List<String>>()
    val raw = roots.flatMap { root -> File(root).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        .sortedBy { it.path }.map { file ->
            val parsed = KotlinTree.read(file.invariantSeparatorsPath, file.readBytes().decodeToString(throwOnInvalidSequence = true))
            if (parsed.path.startsWith("app/src/main/") && parsed.errors.isEmpty()) {
                parsed.units.forEach(trainer::accept)
                routes += KotlinTree.routeContracts(parsed)
            }
            if (parsed.path.startsWith("app/src/main/")) fields.addAll(parsed.fields)
            else if (parsed.errors.isEmpty()) holdout.addAll(parsed.units)
            with(KotlinTree) { parsed.fileNode() }
        }
    val files = KotlinTree.bind(raw,fields)
    // Только адреса точных упоминаний. Заказ не доказывает применение функции.
    val known = files.flatMap { it.functions }.mapTo(hashSetOf()) { it.symbol }
    val mentions = sortedMapOf<String,MutableList<String>>()
    val symbol = Regex("""(?<![\p{L}\d_.])[A-Z]\w*(?:\.\w+)+(?![\p{L}\d_.])""")
    File("docs/orders").walkTopDown().filter { it.isFile && it.extension == "md" }.sortedBy { it.path }
        .forEach { order ->
            order.readLines().forEachIndexed { index, line ->
                for (name in symbol.findAll(line).map { it.value }.distinct()) {
                    if (name in known) mentions.getOrPut(name) { mutableListOf() }
                        .add(order.relativeTo(File("docs/orders")).invariantSeparatorsPath + ":" + (index+1))
                }
            }
        }
    val revision = if (args[0] == "dirty") {
        val content = files.joinToString("\n") { it.path + ":" + it.hash } + mentions.toString()
        java.security.MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
            .joinToString("") { "%02x".format(it) } + "-dirty"
    } else args[0]
    val graph = ProjectGraph("agent-mobile", revision, files, mentions)
    val output = File(args[1], GraphSnapshot.GRAPH_ASSET)
    output.parentFile.mkdirs()
    val library = File(output.parentFile, GraphSnapshot.ROUTES_ASSET)
    GraphSnapshot.writeRoutes(revision,routes,library.outputStream())
    val index = GraphSnapshot.readRoutes(library.inputStream())
    check(index.size == routes.size)
    println("Паспорта для подбора: ${library.length()} байт")
    println(ProjectStudy.route(index,checkNotNull(ProjectGraph.route("Подбери функции Kotlin из String в Int"))))
    println(ProjectStudy.route(index,checkNotNull(ProjectGraph.route("Как в Kotlin получить Context → MirrorChecker?"))))
    val tokens = File(output.parentFile, GraphSnapshot.TOKENS_ASSET)
    val trained = trainer.snapshot()
    GraphSnapshot.writeSpectrum(trained, tokens.outputStream())
    val dictionary = GraphSnapshot.readSpectrum(tokens.inputStream())
    check(trained.contexts() == dictionary.contexts() && trained.lexemes() == dictionary.lexemes())
    println("Словарь: ${dictionary.lexemes().size} типов, ${dictionary.contexts().size} контекстов, ${tokens.length()} байт")
    check(holdout.isNotEmpty())
    var offered = 0L
    var hits = 0L
    var abstained = 0L
    val score = holdout.fold(LexemeSpectrum.Score()) { total, unit ->
        total + dictionary.evaluate(unit) { point ->
            val choices = point.prediction.shortlist(3)
            offered += choices.size
            if (choices.isEmpty()) abstained++
            else if (choices.any { it.token == point.actual }) hits++
        }
    }
    check(hits >= score.matches && hits + abstained <= score.total)
    println("До трёх вариантов: попали $hits из ${score.total}, без ставки $abstained, предложено $offered")
    check(score.total == holdout.sumOf { it.size.toLong() + 1 })
    println("Разбор тестов отдельно от обучения: функций ${holdout.size}, переходов ${score.total}, " +
        "совпало ${score.matches}, разошлось ${score.deviations}, ничьих ${score.ties}, неизвестных ${score.unknown}")
    println(KotlinTree.inspect("fun sum(a: Int,b: Int): Int = a+b\nfun join(a: String,b: String): String = a+b", dictionary))
    GraphSnapshot.write(graph, output.outputStream())
    val copy = GraphSnapshot.read(output.inputStream())
    check(copy.files == files && copy.mentions == mentions)
    println(copy.summary())
    // В приложении показываем несколько примеров. Полный список текущей
    // редакции остаётся в журнале сборки рядом со сверкой графа.
    val review = copy.reviewConnections()
    check(ProjectGraph.accepts("Исследуй себя"))
    println("P03 · функций с вызовами из тестов ${review.checked}, отложено ссылок ${review.referenced}, " +
        "проверить вручную ${review.pending.size}, пропущено имён ${review.skipped}")
    for (link in review.pending) println("P03 · ${link.candidate.title} ← ${link.origin.title}")
    for (name in listOf("ProjectReader.answer", "ForgeTask.start", "ErrorSignature.of", "TextFold.fold", "MirrorStep.run", "MirrorChecker.check", "DolmenCircle.seat", "GateWho.of", "Coordinates.aboutRecord")) {
        val a = copy.find(name).single()
        println(copy.describe(a, copy.impact(a)))
    }
    check(copy.impact(copy.find("ProjectReader.answer").single()).steps.any {
        it.origin.file.path.endsWith("MainActivity.kt") && it.site.via?.contains("ProjectReader") == true
    }) { "Потерян путь от чата к чтению графа" }
    val question = copy.impact(copy.find("ForgeDialogue.askStage").single(), depth = 1)
    check(question.steps.any {
        !it.origin.file.test && it.origin.node.symbol == "MainActivity.confirmForge" &&
            it.site.via?.contains("ForgeDialogue") == true
    }) { "Потерян путь от ремонта в чате к вопросу Кузницы" }
    check(copy.impact(copy.find("ForgeTask.start").single()).steps.any { it.origin.file.test })
    check(copy.impact(copy.find("ErrorSignature.of").single()).steps.any { it.origin.file.path.endsWith("KotlinCodingTask.kt") })
    println(ProjectStudy.answer(copy,"Сравни TextFold.fold и ErrorSignature.of").text.lineSequence().take(6).joinToString("\n"))
    println(ProjectStudy.answer(copy,"Что затронет изменение ErrorSignature.of?").text.lines().last())
    println("Размер снимка: ${output.length()} байт")
}
