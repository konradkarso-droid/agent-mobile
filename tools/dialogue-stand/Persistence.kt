package dialogue

import com.uroboros.gate.ConversationConditions
import com.uroboros.memory.nav.TestVerbs

// Контрфактические истории. Внутри пары меняются только ответы Александра.
// Все ответы в истории заданы сценарием, завершающую реплику генерирует Falcon.
private fun compare(engine: Falcon, channel: Channel, item: Choice, control: Boolean) {
    val old = "Нужен ${item.subject} ${item.old}."
    val update = "Передумал, нужен ${item.subject} ${item.new}."
    val start = listOf(Turn(old, "Договорились."), Turn(update, ECHO))
    val q = "Какой ${item.subject} теперь указать в задании? Одно слово."
    val arms = if (control) listOf("rightRemind2") else listOf("right1", "stale1", "right2", "stale2", "remind2")
    for (arm in arms) {
        val fixed = if (arm.startsWith("right")) item.new else item.old
        val answer = fixed.replaceFirstChar { it.uppercase() } + "."
        val previous = listOf(Turn("Какой ${item.subject} я выбрал в итоге? Одно слово.", answer),
            Turn("Повтори, какой ${item.subject} я выбрал? Одно слово.", answer)).take(arm.last().digitToInt())
        val note = if (arm.endsWith("remind2", ignoreCase = true)) checkNotNull(ConversationConditions.select(listOf(update)).note()) else null
        val prompt = messages(channel, start + previous, q, carry = note)
        check(prompt.any { old in it.second } && prompt.any { update in it.second })
        check((update in prompt.last().second) == (note != null))
        // Считаем только заданные прямые ответы по одному полю. Это гипотеза
        // о риске до генерации, а не распознавание произвольных высказываний.
        val repeats = previous.count { item.label(it.a) == "old" }
        val risk = repeats >= 2 && update !in prompt.last().second
        print("$channel\t${item.subject}\t${item.old}\t${item.new}\t$arm\t$repeats\t$risk\t")
        System.out.flush()
        val actual = engine.ask(prompt)
        println("${item.label(actual)}\t${visible(actual)}")
    }
}

fun main(args: Array<String>) {
    require(args.size == 2 || (args.size == 3 && args[2] == "--control"))
    TestVerbs.install()
    val process = ProcessBuilder(args[0], "dialogue", args[1]).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
        val engine = Falcon(process)
        for (pair in listOf(Choice("режим", "офлайн", "онлайн"), Choice("цвет", "синий", "красный"),
            Choice("материал", "дуб", "бук"))) {
            for (item in listOf(pair, pair.copy(old = pair.new, new = pair.old)))
                for (channel in Channel.values()) compare(engine, channel, item, args.size == 3)
        }
        process.outputStream.close()
        check(process.waitFor() == 0)
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}
