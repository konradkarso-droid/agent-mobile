/** Фиксированный стенд Int. Принимает только два знака, форму и три числа.
 * Исходники и выражения из проектов не исполняются. */
private fun applyInt(op: String, x: Int, y: Int) = when (op) {
    "+" -> x + y
    "-" -> x - y
    "/" -> x / y
    "%" -> x % y
    else -> error("Неизвестная операция")
}

fun main() {
    val output = System.out.bufferedWriter()
    System.`in`.bufferedReader().forEachLine { row ->
        val parts = row.split(' ')
        require(parts.size == 6)
        val (left, right, side) = parts
        val (x, y, z) = parts.drop(3).map { it.toInt() }
        val value = try {
            when (side) {
                "L" -> applyInt(right, applyInt(left, x, y), z)
                "R" -> applyInt(left, x, applyInt(right, y, z))
                else -> error("Неизвестная форма")
            }.toString()
        } catch (_: ArithmeticException) {
            "undefined"
        }
        output.appendLine(value)
    }
    output.flush()
}
