import com.uroboros.project.KotlinTree
import java.util.Base64

// Тот же разбор, что у project.tokens.gz. Пути и исходники файлов остаются у читателя.
fun main() {
    val decoder = Base64.getDecoder()
    System.`in`.bufferedReader(Charsets.US_ASCII).forEachLine { row ->
        val source = decoder.decode(row).decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        val parsed = KotlinTree.read("Part.kt", source)
        require(parsed.errors.isEmpty()) { "Ошибка разбора Kotlin" }
        for (unit in parsed.units) {
            require(unit.none { token -> token.any { it.isWhitespace() } })
            println(unit.joinToString(" "))
        }
        println("-")
    }
}
