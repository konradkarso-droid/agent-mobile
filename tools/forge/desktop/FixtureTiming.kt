import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Только фиксированные учебные функции из этого репозитория. Все входы
 * подготовлены до замера. Время включает вызов, выбор примера и сверку. */
private fun probe(name: String, args: List<Int>): () -> String {
    val a = args.toIntArray()
    return when (name) {
        "balance" -> {
            val changes = a.drop(1).toIntArray()
            val call = { balance(a[0], changes).toString() }
            call
        }
        "payable" -> { { payable(a[0], a[1], a[2]).toString() } }
        "subtotal" -> { { subtotal(a[0], a[1]).toString() } }
        "qualifies" -> { { qualifies(a[0], a[1]).toString() } }
        "free_delivery" -> { { free_delivery(a[0], a[1]).toString() } }
        "bonus" -> { { bonus(a[0], a[1]).toString() } }
        "label" -> { { label() } }
        else -> error("Нет такой пробы")
    }
}

fun main() {
    val rows = System.`in`.bufferedReader().readLines()
    require(rows.size in 1..64)
    val probes = rows.map { row ->
        val (expected, function) = row.split('\t')
        val tokens = function.split(' ')
        expected to probe(tokens.first(), tokens.drop(1).map { it.toInt() })
    }
    val answers = probes.map { (_, call) -> call() }
    val observed = probes.indices.map { answers[it] != probes[it].first }
    println(answers.joinToString("\t"))
    // Сравниваем одинаковый объём работы. Пул общий, ожидание обоих
    // результатов учитывается. Мелкие серии повторяются для точности часов.
    val pool = Executors.newFixedThreadPool(2)
    try {
        // Первый крупный блок прогревает весь путь до начала малых серий.
        for ((block, size) in listOf(4096, 1, 16, 256, 4096).withIndex()) {
            val batches = maxOf(1, 256 / size)
            val split = probes.size / 2
            fun count(from: Int, end: Int): Int {
                var misses = 0
                repeat(size) {
                    for (i in from until end) {
                        val (expected, call) = probes[i]
                        if (call() != expected) misses++
                    }
                }
                return misses
            }
            val tasks = listOf(Callable { count(0, split) }, Callable { count(split, probes.size) })
            fun measure(parallel: Boolean): Long {
                val start = System.nanoTime()
                var misses = 0
                repeat(batches) {
                    misses += if (parallel) pool.invokeAll(tasks).sumOf { it.get() }
                              else count(0, split) + count(split, probes.size)
                }
                val elapsed = System.nanoTime() - start
                check(misses == observed.count { it } * size * batches)
                return elapsed / batches
            }
            repeat(20) { n ->
                val first = n % 2 == 0
                val a = measure(first)
                val b = measure(!first)
                if (block > 0 && n >= 9) println("$size ${if (first) b else a} ${if (first) a else b}")
            }
        }
    } finally {
        pool.shutdownNow()
    }
}
