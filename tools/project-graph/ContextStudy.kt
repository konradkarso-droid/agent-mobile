import com.uroboros.project.GraphSnapshot
import com.uroboros.project.ProjectContext
import com.uroboros.project.ProjectGraph
import java.io.File

/**
 * Парное сравнение на одном снимке без личной истории. Учитываем файл теста
 * среди первых четырёх имён. Выполнение и качество проверок измеряются отдельно.
 */
fun main(args: Array<String>) {
    val graph = File(args.single()).inputStream().use(GraphSnapshot::read)
    var trials = 0
    var ordinary = 0
    var selected = 0
    var lost = 0
    var shorter = 0
    var oldBytes = 0
    var newBytes = 0
    for (file in graph.files) {
        if (file.test || "/will/forge/" !in file.path || file.errors.isNotEmpty()) continue
        for (node in file.functions) {
            val symbol = node.symbol
            if (node.partial || ProjectGraph.question("Что затронет изменение $symbol?") != listOf(symbol)) continue
            val root = graph.find(symbol).singleOrNull() ?: continue
            val impact = graph.impact(root)
            val paths = impact.steps.map { it.origin.file.path }.distinct().filter { it != file.path }
            if (paths.size <= 4) continue
            val tests = impact.steps.map { it.origin.file }.filter { it.test && it.path.endsWith("Test.kt") }
                .map { it.path }.toSet()
            if (tests.isEmpty()) continue
            val before = paths.take(4)
            val after = ProjectContext(listOf(impact)).select(paths, 4)
            val cost = ProjectContext.names(before).toByteArray().size
            val spent = ProjectContext.names(after).toByteArray().size
            check(spent <= cost && after.size <= 4 && after.all { it in paths })
            oldBytes += cost
            newBytes += spent
            trials++
            if (before.any { it in tests }) ordinary++
            if (after.any { it in tests }) selected++
            if (before.any { it in tests } && after.none { it in tests }) lost++
            if (after.size < before.size) shorter++
        }
    }
    println("Снимок ${graph.revision} · выборок $trials · с тестом $ordinary → $selected · утратили тест $lost")
    println("Байт UTF-8 в списках $oldBytes → $newBytes · списков короче четырёх $shorter")
}
