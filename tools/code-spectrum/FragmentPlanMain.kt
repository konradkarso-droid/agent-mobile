import com.uroboros.util.FragmentContracts
import java.io.File

/** Запрос без Kotlin PSI: только JRE и сохранённая библиотека. */
fun main(args: Array<String>) {
    require(args.size >= 4) {
        "java -jar fragment-reader.jar <contracts.tsv> <цель-тип> <макс-шагов> <макс-просмотров> [доступные типы...]"
    }
    val index = File(args[0]).useLines { FragmentContracts.Index.read(it) }
    val plan = index.plan(args[1], args.drop(4).toSet(), args[2].toInt(), args[3].toInt())
    println("Парсер источника ${index.compiler}; паспортов ${index.size}; просмотрено ${plan.inspected}")
    println("Статус: ${plan.status} — только гипотеза по явным написаниям типов")
    plan.steps.forEachIndexed { i, c ->
        println("${i + 1}. ${c.path}:${c.start}..${c.end} ${c.name}(${c.parameters.joinToString { it.type ?: "?" }}) -> ${c.output ?: "?"}")
        println("   SHA-256 исходника: ${c.sha256}; receiver=${c.receiver ?: "нет"}; признаки=${c.marks.joinToString()}")
    }
}
