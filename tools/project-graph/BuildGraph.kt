import com.uroboros.project.*
import java.io.File
import com.uroboros.util.LexemeSpectrum

fun main(args: Array<String>) {
    require(args.size == 2)
    val roots = listOf("app/src/main/java", "app/src/test/java", "app/src/androidTest/java")
    val trainer = LexemeSpectrum.Trainer()
    val files = roots.flatMap { root -> File(root).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        .sortedBy { it.path }.map { file ->
            val parsed = KotlinTree.read(file.invariantSeparatorsPath, file.readBytes().decodeToString(throwOnInvalidSequence = true))
            if (parsed.path.startsWith("app/src/main/") && parsed.errors.isEmpty())
                parsed.units.forEach(trainer::accept)
            with(KotlinTree) { parsed.fileNode() }
        }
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
    val output = File(args[1])
    output.parentFile.mkdirs()
    val tokens = File(output.parentFile, "project.tokens.gz")
    val trained = trainer.snapshot()
    GraphSnapshot.writeSpectrum(trained, tokens.outputStream())
    val dictionary = GraphSnapshot.readSpectrum(tokens.inputStream())
    check(trained.contexts() == dictionary.contexts() && trained.lexemes() == dictionary.lexemes())
    println("Словарь: ${dictionary.lexemes().size} типов, ${dictionary.contexts().size} контекстов, ${tokens.length()} байт")
    println(KotlinTree.inspect("fun sum(a: Int,b: Int): Int = a+b\nfun join(a: String,b: String): String = a+b", dictionary))
    GraphSnapshot.write(graph, output.outputStream())
    val copy = GraphSnapshot.read(output.inputStream())
    check(copy.files == files && copy.mentions == mentions)
    println(copy.summary())
    for (name in listOf("ForgeTask.start", "ErrorSignature.of", "TextFold.fold", "MirrorStep.run", "MirrorChecker.check", "DolmenCircle.seat", "GateWho.of", "Coordinates.aboutRecord")) {
        val a = copy.find(name).single()
        println(copy.describe(a, copy.impact(a)))
    }
    check(copy.impact(copy.find("ForgeTask.start").single()).steps.any { it.origin.file.test })
    check(copy.impact(copy.find("ErrorSignature.of").single()).steps.any { it.origin.file.path.endsWith("KotlinCodingTask.kt") })
    println(ProjectStudy.answer(copy,"Сравни TextFold.fold и ErrorSignature.of").text.lineSequence().take(6).joinToString("\n"))
    println(ProjectStudy.answer(copy,"Что затронет изменение ErrorSignature.of?").text.lines().last())
    println("Размер снимка: ${output.length()} байт")
}
