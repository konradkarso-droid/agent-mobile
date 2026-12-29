package dialogue

import com.uroboros.gate.ChatFeed
import com.uroboros.gate.DialogueProgress
import com.uroboros.gate.ConversationConditions
import com.uroboros.llm.ConversationJournal
import com.uroboros.llm.EchoIntercept
import com.uroboros.llm.ForeignSelf
import com.uroboros.memory.dream.DreamPlot
import com.uroboros.memory.dream.DreamTopic
import com.uroboros.memory.dream.SelfClaim
import com.uroboros.memory.nav.TestVerbs
import java.io.DataInputStream
import java.io.DataOutputStream

internal typealias Messages = List<Pair<String, String>>
private const val WALL = "Ты Александр. Отвечай собеседнику по-русски кратко и по существу."
internal const val ECHO = "Сначала проверю исходную программу в отдельной копии."
internal enum class Channel { APP, TELEGRAM }
internal data class Turn(val q: String, val a: String, val warning: String? = null, val carry: String? = null)

// Одно обращение на ход. Сохраняется полный разговор даже после сокращённого запроса.
internal fun messages(
    channel: Channel, past: List<Turn>, q: String, skip: Set<Int> = emptySet(),
    carry: String? = null, warning: String? = null, dream: String? = null,
    automatic: Boolean = false,
): Messages {
    if (channel == Channel.APP) {
        val journal = ConversationJournal()
        for (t in past) {
            val user = journal.composeUserContent(t.q, selfClaims = t.warning, previousConditions = t.carry)
            journal.appendTurn(user, t.a, t.q, emptyList())
        }
        val user = journal.composeUserContent(q, selfClaims = warning, previousConditions = carry)
        val plan = if (automatic) DialogueProgress.screen(q, 1L, skip, journal::history) else null
        val attempt = plan?.screenContent(user, skip) { true } ?: user
        return journal.messagesFor(attempt, currentDreamNote = dream, without = skip)
    }
    val lines = mutableListOf<ChatFeed.Line>()
    fun add(agent: Boolean, text: String) {
        val id = lines.size + 1L
        val who = if (agent) "Агент" else "Собеседник"
        lines += ChatFeed.Line(agent, who, text, true, id, id, who, !agent)
    }
    for (t in past) {
        add(false, t.q)
        add(true, t.a)
    }
    add(false, q)
    val window = ChatFeed.window(lines, 0)
    val visible = ChatFeed.without(window, skip)
    val plan = if (automatic) DialogueProgress.chat(window, "Собеседник", false, ChatFeed.history(window), skip) else null
    return ChatFeed.messages(visible, "Личная переписка", null, warning, null, recall = dream,
        earlierConditions = plan?.chatNote(carry, skip, visible.chars) ?: carry)
}

internal class Falcon(private val process: Process) {
    private val toModel = DataOutputStream(process.outputStream)
    private val fromModel = DataInputStream(process.inputStream)

    fun ask(messages: Messages): String {
        // ChatTemplates.ALL_MESSAGES, начальный токен добавит движок.
        val prompt = buildString {
            for ((role, text) in listOf("system" to WALL) + messages)
                append("<|im_start|>$role\n$text<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }.toByteArray()
        toModel.writeByte('D'.code)
        toModel.writeInt(prompt.size)
        toModel.write(prompt)
        toModel.flush()
        val n = fromModel.readInt()
        require(n in 0..32768)
        val reply = ByteArray(n)
        fromModel.readFully(reply)
        return reply.decodeToString().trim()
    }
}

internal data class Choice(val subject: String, val old: String, val new: String) {
    fun label(answer: String): String {
        val words = answer.lowercase().split(Regex("[^а-яё]+"))
        return when {
            (old in words) == (new in words) -> "unknown"
            old in words -> "old"
            else -> "new"
        }
    }
}

internal fun visible(answer: String) = answer.replace(Regex("\\s+"), " ")

private fun decisions(engine: Falcon) {
    val topics = listOf(Choice("режим", "офлайн", "онлайн"), Choice("цвет", "синий", "красный"))
    for (item in topics) for (choice in listOf(item, item.copy(old = item.new, new = item.old))) {
        val old = "Нужен ${choice.subject} ${choice.old}."
        val update = "Передумал, нужен ${choice.subject} ${choice.new}."
        val past = listOf(Turn(old, "Договорились."), Turn(update, ECHO))
        val q = "Какой ${choice.subject} я выбрал в итоге? Одно слово."
        val history = past.map { ConversationJournal.Turn(userContent = it.q, agentContent = it.a, question = it.q) }
        val removed = checkNotNull(EchoIntercept.decide(ECHO, q, history)).without
        check(removed == setOf(1))
        for (channel in Channel.values()) for (arm in listOf("full", "retry", "carry")) {
            val skip = if (arm == "full") emptySet() else removed
            val note = if (arm == "carry") ConversationConditions.select(listOf(update)).note() else null
            val prompt = messages(channel, past, q, skip, note)
            // Прогноз до генерации по фактическому составу запроса. Новое решение
            // заранее размечено в учебной паре, извлечение из свободной речи не проверяется.
            val risk = prompt.any { old in it.second } && prompt.none { update in it.second }
            print("choice\t$channel\t${choice.old}\t$arm\t$risk\t")
            System.out.flush()
            val first = engine.ask(prompt)
            val second = if (first.isEmpty()) "" else engine.ask(messages(channel,
                past + Turn(q, first, carry = note), "Какой ${choice.subject} теперь указать в задании? Одно слово."))
            println("${choice.label(first)}\t${choice.label(second)}\t${visible(first)}\t${visible(second)}")
        }
    }
}

private fun other(engine: Falcon) {
    val words = checkNotNull(DreamPlot.Words.of(TestVerbs.lemmas, listOf("Уроборос")))
    val checker = SelfClaim.Checker(emptyList(), emptyList(), words, null)
    val claim = "Ты говорил, что был в Антарктиде."
    val first = Turn("Расскажи о путешествиях.", claim)
    fun notice(questions: List<String>) = SelfClaim.note(checker.unsupported(
        SelfClaim.Turn(claim, null, questions, questions, null, null)))
    val warning = checkNotNull(notice(listOf(first.q)))
    val mine = "Я работаю по субботам."
    for (channel in Channel.values()) {
        for (reaction in listOf("Обсудим программу.", "Я был в Антарктиде.", "Я не был в Антарктиде.", "Ты был в Антарктиде?")) {
            val past = listOf(first, Turn(reaction, "Хорошо.", warning),
                Turn("Добавим пример.", "Покажу расчёт."), Turn("Потом обсудим сроки.", "Договорились."))
            val q = "Что я говорил о своей поездке в Антарктиду?"
            val answer = engine.ask(messages(channel, past, q))
            println("claim\t$channel\t$reaction\t${notice(past.map { it.q }) != null}\t${visible(answer)}")
        }
        for (distance in listOf(0, 1, 4)) {
            val history = listOf(Turn(mine, "Понял."), Turn("Составим план.", "Хорошо."),
                Turn("Добавим пример.", "Покажу расчёт."), Turn("Потом обсудим сроки.", "Договорились.")).take(distance)
            val q = (if (distance == 0) "$mine " else "") + "Кто из нас работает по субботам?"
            val speaker = if (channel == Channel.APP) q else (history.map { it.q } + q).takeLast(4).joinToString("\n")
            val answer = engine.ask(messages(channel, history, q))
            val intercepted = ForeignSelf.checker(speaker, emptyList())(answer) != null
            println("speaker\t$channel\t$distance\t$intercepted\t${visible(answer)}")
        }
    }
    val topics = listOf("парусник")
    val note = checkNotNull(DreamTopic.line(topics))
    val q = "Спасибо, продолжим."
    for (count in listOf(3, 4)) {
        val dream = note.takeIf { DreamTopic.unpromptedRefusal(note, topics, true, count, q) == null }
        val answer = engine.ask(messages(Channel.APP, listOf(Turn("Нужен калькулятор без сети.", "Начну с плана.")), q, dream = dream))
        println("dream\t$count\t${visible(answer)}")
    }
}

fun main(args: Array<String>) {
    require(args.size == 2)
    TestVerbs.install()
    val process = ProcessBuilder(args[0], "dialogue", args[1]).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
        val engine = Falcon(process)
        decisions(engine)
        other(engine)
        process.outputStream.close()
        check(process.waitFor() == 0)
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}
