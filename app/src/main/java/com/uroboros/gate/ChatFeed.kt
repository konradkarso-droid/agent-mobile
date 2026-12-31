package com.uroboros.gate

import com.uroboros.llm.ConversationJournal
import com.uroboros.llm.EchoIntercept
import com.uroboros.llm.Glance
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.PersonKey
import com.uroboros.memory.nav.Episodes
import com.uroboros.memory.nav.Prochnost

/**
 * Что модель читает на ходе чата телеграма: лента своего чата и записи
 * памяти, дозволенные этому чату. Стену ставит движок сам
 * (LlmEngine.generateChatFlow).
 *
 * ЗАПИСИ ПАМЯТИ — ПО ГРАНИЦЕ ЧАТА, только текущего хода. Кто что вправе
 * увидеть и чем за это заплачено — у [ChatRecall]; сюда приходит готовое
 * сообщение. Стоит оно сообщением агента сразу перед текущей репликой — как
 * записи на экране и по тем же причинам (ConversationJournal.messagesFor,
 * «ЗАПИСИ ПАМЯТИ»): в ленту чатов не ложится, на следующем ходе записи
 * отбираются заново. Кроме них и строк ленты сюда приходит только то, что
 * код собрал из этой же ленты (нить [ChatThread], обещания этого чата), и
 * доска приборов, когда агент на неё глянул (llm.Glance).
 *
 * ГОЛОСА — правило подачи моста агента: агент — ассистент; все остальные, и
 * владелец в телеграме тоже, — собеседник с подписью «Имя:». Подряд идущие
 * чужие строки — одним сообщением собеседника, по строке на реплику, подпись
 * с первого знака (пробел перед ней сдвигает границу реплики на токен).
 *
 * ЧТО ЧИТАЕТ МОДЕЛЬ — только строки, которые кольцо отдаёт модели
 * (AddressSorter.modelReads), и свои ответы агента. Общее группы до модели
 * доходит только выжимкой нити.
 *
 * ОКНО — СКАЧКАМИ, А НЕ ПО СТРОКЕ ([window]). Начало окна стоит на месте, пока
 * лента от него до текущей строки влезает в [BUDGET_CHARS], а когда перестаёт
 * влезать — переезжает разом на [STEP_CHARS] вперёд. Зачем: движок берёт
 * обсчитанное начало запроса готовым, только если оно совпало токен в токен,
 * а модель с Mamba-слоями — только начало, снятое снимком (`gguf_lib.cpp`,
 * «СНИМОК ЛЕНТЫ»). Окно, режущееся с конца по строке, меняет начало запроса с
 * каждой новой репликой, как только лента длиннее окна, и совпадения не
 * бывает никогда.
 *
 * ГДЕ ВСТАЁТ НАЧАЛО — на сетке шагом [STEP_CHARS] по смещению строки от начала
 * чата: сумме [cost] всех читаемых строк перед ней. Не от того, сколько строк
 * сейчас прочитано из базы, поэтому начало одно и то же при любом числе
 * прочитанных строк и после перезапуска, и хранить его не нужно. Смещение до
 * первой прочитанной строки считает база (ChatLineDao.readCostBefore) той же
 * мерой, что [cost]: буквы как кодовые точки — так считает `LENGTH` в SQLite, —
 * а не единицы UTF-16, как `String.length` (эмодзи — две). Разойдись меры —
 * сетка сдвигалась бы всякий раз, когда строка уходит из прочитанного в
 * подсчёт базы, и окно прыгало бы зря.
 *
 * Начинается окно со строки собеседника: ответ агента без реплики, на которую
 * он отвечал, читался бы его собственной затравкой. Текущая строка — всегда,
 * даже длиннее окна.
 *
 * СТРОКИ СИСТЕМЫ — блоками «[Мне от системы: …]» в сообщении собеседника, как
 * у экрана (ConversationJournal.toAgent). Собирает их код, не текст людей.
 * Место каждой — по тому, как часто она меняется:
 *  - первым сообщением окна — где агент ([placeLine]) и голова нити (что ушло
 *    за начало окна, ChatThread.headText): они меняются только со скачком
 *    окна, и начало запроса между скачками остаётся тем же;
 *  - перед текущей репликой — конец нити: где ещё я говорил перед этим
 *    (CrossChannel, только личке владельца), фон группы (ChatThread.tailText),
 *    обещания этого чата (ChatPromises.chatText), — и проверка на прочность:
 *    они свои на каждом ходе.
 *    Поставленные в начало, они меняли бы начало запроса каждый ход.
 * Записи памяти хода — тоже перед текущей репликой и по той же причине, но
 * своим сообщением агента, а не строкой системы: записи — сказанное в
 * разговоре, а не собранное кодом.
 *
 * РАЗГОВОР — ОКНО НЕ ЗАХОДИТ ЗА ЕГО НАЧАЛО ([conversations]). Новый разговор
 * открывают тишина дольше [CONVERSATION_SILENCE_MS] между читаемыми строками и
 * установка сборки между ними (как «Начать заново» у эпизода экрана,
 * memory.nav.Episodes). Зачем: малая модель повторяет свои старые ответы из
 * ленты слово в слово — и ошибочные, и написанные прежней сборкой, — а видя
 * в ленте ответы о приборах без вызова, сама приборы не зовёт. На чистой
 * ленте этого нет. Строки прежних разговоров остаются в ленте чатов (подхват,
 * обещания, суд читают её целиком); модель видит от них только выжимку нити
 * (ChatThread). Сетка окна внутри разговора — от его начала.
 *
 * ЧЕГО НЕ УМЕЕТ: окно меряется знаками, а не токенами; что дальше окна, модель
 * видит только выжимкой нити; строк о себе и снов нет, записи — только
 * дозволенные чату ([ChatRecall], «ЧЕГО НЕ УМЕЕТ»); после скачка
 * окна чат обсчитывается заново один раз; если читаемые строки так коротки,
 * что прочитанные не набирают и окна, начало встаёт на первую прочитанную и
 * съезжает вместе с ней.
 *
 * Чистый объект.
 */
object ChatFeed {

    /** Объявленное число, не подобранное: окно ленты чата для модели, знаков. */
    const val BUDGET_CHARS = 2400

    /**
     * Шаг сетки начала окна — половина окна: после скачка окно заполнено
     * наполовину и растёт до следующего скачка. Объявленное число, не
     * подобранное: меньше — чаще полный пересчёт чата, больше — меньше ленты
     * в окне сразу после скачка.
     */
    const val STEP_CHARS = BUDGET_CHARS / 2

    /**
     * Тишина в чате, после которой начинается новый разговор, — 3 часа.
     * Объявленное число, не подобранное (решение владельца), больше часа
     * эпизода экрана: в телеграме отвечают с перерывами, и разговор не должен
     * рваться на каждом. Короче — агент чаще теряет начатое; длиннее — дольше
     * живут в окне старые ответы.
     */
    const val CONVERSATION_SILENCE_MS = 3 * 60 * 60_000L

    /**
     * Номера разговоров для строк [ats] (время строк по порядку ленты):
     * тишина дольше [CONVERSATION_SILENCE_MS] или установка сборки в
     * [installedAt] между двумя строками открывают новый. null — время
     * установки не известно, делит только тишина.
     */
    fun conversations(ats: List<Long>, installedAt: Long?): List<Int> =
        Episodes.number(
            ats.mapIndexed { i, at ->
                Episodes.Point(at, closedBefore = i > 0 && installedAt != null && ats[i - 1] < installedAt && at >= installedAt)
            },
            CONVERSATION_SILENCE_MS,
        )

    /** Почему начался разговор окна: с чего и когда. [byBuild] — установка сборки, иначе тишина [silenceMs]. */
    data class Opened(val at: Long, val byBuild: Boolean, val silenceMs: Long)

    /**
     * Строка ленты для подачи: свой ответ агента или реплика с подписью.
     * [id] — номер строки в ленте чата (llm.ChatLine.id); [at] — её время, мс.
     */
    data class Line(
        val isAgent: Boolean,
        val signature: String,
        val text: String,
        val modelReads: Boolean,
        val id: Long = 0,
        val at: Long = 0,
        /** Ключ того, кто написал (ChatLine.sender); пусто — не из базы. */
        val sender: String = "",
        /** Обращение человека к агенту. Простого допуска строки в окно недостаточно. */
        val addressed: Boolean = false,
        /** Только в представлении для модели. Подпись в базе и для сверки с памятью прежняя. */
        val groupRole: String? = null,
        /** Автор сообщения, к которому привязан ответ. На права не влияет. */
        val replyTo: String? = null,
        val confirmed: Boolean = false,
        val isBot: Boolean = false,
    ) {
        val displayed: String get() = when {
            !isAgent && isBot -> "$signature (" + listOfNotNull(groupRole, "бот").joinToString(" · ") + ")"
            groupRole == null -> signature
            isAgent -> ConversationJournal.toAgent(groupRole)
            else -> "$signature ($groupRole)"
        }
    }

    /** Цена строки в окне: буквы текста и подписи и два знака на «: » или перенос. Мера — в шапке, «ГДЕ ВСТАЁТ НАЧАЛО». */
    fun cost(text: String, signature: String): Long =
        text.codePointCount(0, text.length).toLong() + signature.codePointCount(0, signature.length) + 2

    fun cost(line: Line): Long = cost(line.text, line.displayed)

    /**
     * Окно модели: [lines] — строки окна по порядку; [grid] — точка сетки, от
     * которой оно начато; [chars] — сколько в нём знаков мерой [cost].
     */
    data class Window(val lines: List<Line>, val grid: Long, val chars: Long, val opened: Opened? = null) {
        val startId: Long get() = lines.first().id

        /** Окно начинается с начала разговора: перед ним — только прежние разговоры. */
        val startsConversation: Boolean get() = opened != null && opened.at == lines.first().at
    }

    /**
     * Окно для ответа на последнюю строку [lines] (по порядку, старые первыми).
     * [readOffset] — смещение первой читаемой строки [lines] от начала чата:
     * сумма [cost] всех читаемых строк чата перед ней. [installedAt] — когда
     * установлена сборка (для [conversations]), null — не известно.
     *
     * Начало разговора ищется среди [lines]: найдено не первой строкой — окно
     * и сетка от него, иначе — от начала чата, как до разговоров. Поэтому
     * разговор длиннее прочитанного однажды переедет с сетки разговора на
     * сетку чата: один лишний скачок окна.
     */
    fun window(
        lines: List<Line>,
        readOffset: Long,
        budgetChars: Int = BUDGET_CHARS,
        stepChars: Int = STEP_CHARS,
        installedAt: Long? = null,
    ): Window {
        require(lines.isNotEmpty() && !lines.last().isAgent) { "последней должна быть реплика собеседника" }
        require(stepChars in 1..budgetChars) { "шаг сетки — от 1 до окна" }
        val all = lines.filter { it.isAgent || it.modelReads }.let { if (it.lastOrNull() === lines.last()) it else it + lines.last() }
        val numbers = conversations(all.map { it.at }, installedAt)
        val from = numbers.indexOfFirst { it == numbers.last() }
        val opened = if (from > 0) {
            val prev = all[from - 1].at
            val at = all[from].at
            Opened(at, byBuild = installedAt != null && prev < installedAt && at >= installedAt, silenceMs = at - prev)
        } else null
        val read = if (from > 0) all.subList(from, all.size) else all
        val offsets = LongArray(read.size)
        var end = if (from > 0) 0L else readOffset
        for ((i, line) in read.withIndex()) {
            offsets[i] = end
            end += cost(line)
        }
        val grid = if (end <= budgetChars) 0L else ceilTo(end - budgetChars, stepChars.toLong())
        var start = offsets.indexOfFirst { it >= grid }.let { if (it < 0) read.lastIndex else it }
        // Последняя — реплика собеседника, так что цикл кончается на ней самое позднее.
        while (read[start].isAgent) start++
        return Window(read.subList(start, read.size).toList(), grid, end - offsets[start], opened)
    }

    private fun ceilTo(x: Long, step: Long): Long = (x + step - 1) / step * step

    /**
     * Сообщения модели для ответа на последнюю строку окна [window]. [place] —
     * строка «где я» ([placeLine]); [head] — голова нити (ChatThread) или
     * null; [tail] — конец нити одним блоком (шапка, «СТРОКИ СИСТЕМЫ») или
     * null; [prochnost] — строка проверки на прочность к
     * текущей реплике или null; [recall] — записи памяти этого хода одним
     * сообщением агента ([ChatRecall.message]) или null. Места строк — в
     * шапке, «СТРОКИ СИСТЕМЫ».
     */
    fun messages(
        window: Window,
        place: String,
        head: String?,
        tail: String?,
        prochnost: String?,
        recall: String? = null,
        earlierConditions: String? = null,
    ): List<Pair<String, String>> {
        val lines = window.lines
        require(lines.isNotEmpty() && !lines.last().isAgent) { "последней должна быть реплика собеседника" }
        val out = ArrayList<Pair<String, String>>()
        val pending = ArrayList<String>()
        fun flush(last: Boolean) {
            if (pending.isEmpty()) return
            val blocks = ArrayList<String>(6)
            if (out.isEmpty()) {
                blocks += ConversationJournal.toAgent(place)
                if (!head.isNullOrBlank()) blocks += ConversationJournal.toAgent(head)
            }
            // Прежние слова — в изменяемой части текущего сообщения собеседника.
            // Они не получают системную подпись и не меняют начало снимка.
            if (last && !earlierConditions.isNullOrBlank()) blocks += earlierConditions
            // Строка прочности — последней перед текущей репликой: её «ниже» указывает на неё.
            val notes = if (last) listOfNotNull(tail?.takeIf { it.isNotBlank() }, prochnost?.takeIf { it.isNotBlank() }) else emptyList()
            if (notes.isNotEmpty()) {
                if (pending.size > 1) blocks += pending.dropLast(1).joinToString("\n")
                notes.forEach { blocks += ConversationJournal.toAgent(it) }
                blocks += pending.last()
            } else blocks += pending.joinToString("\n")
            // Записи хода — после того как блоки собраны: строка «где я» стоит в
            // первом сообщении собеседника, даже когда записи встают перед ним.
            if (last && !recall.isNullOrBlank()) out += ConversationJournal.ROLE_ASSISTANT to recall
            out += ConversationJournal.ROLE_USER to blocks.joinToString("\n\n")
            pending.clear()
        }
        for ((i, line) in lines.withIndex()) {
            if (line.isAgent) {
                // Адрес ставим со стороны контекста. Слова самого агента
                // остаются дословными для повтора и сверки своей речи.
                if (line.groupRole != null && pending.isNotEmpty()) pending += line.displayed
                flush(last = false)
                out += ConversationJournal.ROLE_ASSISTANT to line.text
            } else {
                pending += "${line.displayed}: ${line.text}"
                if (i == lines.lastIndex) flush(last = true)
            }
        }
        return out
    }

    /**
     * Ходы окна для мер перехвата (llm.AnswerLadder.Ribbon.history): ход — свой
     * ответ агента и реплики собеседников перед ним, от прошлого ответа (или
     * начала окна). Номер хода — его номер среди ответов агента в окне; его же
     * принимает [without]. Реплики — текстом, без подписей: подписи — имена, а
     * не слова реплики, и мера зеркала считала бы их совпадением.
     *
     * ЧЕГО НЕ УМЕЕТ: ответов агента за началом окна не видит — повтор того, что
     * окна не видно, не ловится.
     */
    fun history(window: Window): List<ConversationJournal.Turn> {
        val out = ArrayList<ConversationJournal.Turn>()
        val asked = ArrayList<String>()
        for (line in window.lines) {
            if (!line.isAgent) {
                asked += line.text
                continue
            }
            val q = asked.joinToString("\n")
            out += ConversationJournal.Turn(userContent = q, agentContent = line.text, question = q, at = line.at)
            asked.clear()
        }
        return out
    }

    /** В личке нужна цепочка «тот же автор, Александр, тот же автор».
     * Не восстанавливаем адресата из подписи, общего чата или нескольких строк. */
    internal fun requestedAnswer(window: Window, author: String?, direct: Boolean): String? {
        val lines = window.lines
        if (!direct || author.isNullOrBlank() || lines.size < 3) return null
        fun own(line: Line) = !line.isAgent && line.modelReads && line.addressed && line.sender == author
        val current = lines.last()
        if (!own(current) || !EchoIntercept.asksForLast(current.text)) return null
        val reply = lines[lines.lastIndex - 1]
        val previous = lines[lines.lastIndex - 2]
        if (!reply.isAgent || !reply.modelReads || reply.text.isBlank() || !own(previous) ||
            previous.text.isBlank() || lines.getOrNull(lines.lastIndex - 3)?.isAgent == false) return null
        if (previous.at <= 0L || reply.at < previous.at || current.at < reply.at ||
            current.at - reply.at > CONVERSATION_SILENCE_MS ||
            reply.at - previous.at > CONVERSATION_SILENCE_MS) return null
        return reply.text
    }

    /** Та же нумерация, что у without. Подпись и общий текст вопроса
     * не могут подменить отправителя текущего обращения. */
    internal fun choiceHistory(window: Window, sender: String): List<com.uroboros.memory.nav.ChoiceTrace.Line> {
        val lines = window.lines
        val current = lines.lastOrNull() ?: return emptyList()
        if (sender.isBlank() || current.sender != sender || !current.addressed || current.isAgent)
            return emptyList()
        var turn = 0
        return buildList {
            for (line in lines.dropLast(1)) {
                if (line.isAgent) turn++
                else if (line.sender == sender && line.modelReads && line.addressed)
                    add(com.uroboros.memory.nav.ChoiceTrace.Line(sender, line.text, turn))
            }
        }
    }

    /** Реплики собеседников после последнего ответа агента в окне — текстом, по строке: вопрос этого хода. */
    fun question(window: Window): String =
        window.lines.takeLastWhile { !it.isAgent }.joinToString("\n") { it.text }

    /** Из всего вопроса только эта строка может вызвать доску по слову.
     * При подтверждении обращения здесь уже восстановлена исходная реплика. */
    fun currentText(window: Window, lineId: Long, sender: String): String =
        window.lines.lastOrNull()?.takeIf { it.id == lineId && !it.isAgent && it.sender == sender }?.text.orEmpty()

    /**
     * Окно без ходов [turns] (номера — как у [history]): ответ агента и реплики
     * перед ним уходят из окна. Текущая реплика остаётся всегда.
     *
     * Начало окна от этого сдвигается, поэтому снимок ленты такому запросу не
     * положен (llm.AnswerLadder.Ribbon.stableMessages) — он обсчитывается от стены.
     */
    fun without(window: Window, turns: Set<Int>): Window {
        if (turns.isEmpty()) return window
        val keep = ArrayList<Line>()
        val pending = ArrayList<Line>()
        var turn = 0
        for (line in window.lines) {
            if (!line.isAgent) {
                pending += line
                continue
            }
            if (turn !in turns) {
                keep += pending
                keep += line
            }
            pending.clear()
            turn++
        }
        keep += pending
        return Window(keep, window.grid, keep.sumOf(::cost))
    }

    /**
     * Сколько первых сообщений [messages] не изменится на следующем ходе, пока
     * окно не прыгнуло, — граница снимка ленты (LlmEngine.generateChatFlow):
     * все, кроме последнего. Последнее несёт хвост нити и строку прочности
     * этого хода, на следующем оно станет прошлым уже без них. [recall] —
     * перед последним стоит сообщение с записями хода ([messages]): на
     * следующем ходе его не будет, и граница — перед ним.
     */
    fun stableMessages(messages: List<Pair<String, String>>, recall: Boolean = false): Int =
        (messages.size - if (recall) 2 else 1).coerceAtLeast(0)

    /**
     * Строка проверки на прочность к реплике чата [line] или null. Реплика из
     * телеграма никогда не «от владельца»: права даёт экран за замком, а не
     * аккаунт телеграма, — даже отмеченный «это я». [agentSaid] — свои ответы
     * агента в этом чате, по порядку; [selfLines] — строки о себе (стена).
     */
    fun prochnostNote(line: String, agentSaid: List<String>, selfLines: List<String>): String? {
        val trigger = prochnostTrigger(line)
        val found = if (trigger is Prochnost.Trigger.Active && Prochnost.Kind.OWN_WORDS in trigger.kinds)
            Prochnost.foundIn(agentSaid, line) else emptyList()
        return Prochnost.note(trigger, line, selfLines, found)
    }

    /** Строки о себе из стены [wall] — для [prochnostNote]: всё до блока приборов, по строке, без пустых. */
    fun selfLines(wall: String): List<String> =
        wall.substringBefore(Glance.WALL_BLOCK).lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Включение проверки на прочность для реплики чата — всегда как не от владельца (см. [prochnostNote]). */
    fun prochnostTrigger(line: String): Prochnost.Trigger = Prochnost.trigger(line, fromOwner = false, painShift = null)

    /**
     * Строка «где я» — первым блоком окна. [chatTitle] — название группы;
     * [ownerSignature] — подпись владельца в его личке. В группе роль стоит
     * у каждой реплики отдельно, общая пометка имени смешала бы тёзок.
     */
    fun placeLine(direct: Boolean, chatTitle: String?, ownerSignature: String?): String {
        val where = if (direct) "Это телеграм, личка. Собеседник подписан своим именем из телеграма."
        else "Это телеграм, группа${chatTitle?.let { " «$it»" } ?: ""}. Каждая реплика подписана именем автора; не всё в группе сказано мне."
        if (!direct) return "$where Различай людей по пометкам в скобках, даже если имена совпали. Номера местные."
        return if (ownerSignature == null) where else "$where «$ownerSignature» — мой владелец, отмечен на экране телефона."
    }
}

/**
 * На один ответ в одной ветке, включая повторные попытки, нить и воспоминания.
 * Ключи остаются здесь. Совпадение имени не назначает роль, смена имени не меняет номер.
 * Только подписи для чтения. Права и видимость проверяются отдельно по исходным ключам.
 */
class GroupSpeakers(private val ownerKey: String?, private val agentKey: String? = null) {
    private val numbers = mutableMapOf<PersonKey, Int>()

    fun role(key: String?): String = when (val person = Coordinates.personOf(key, ownerKey, agentKey)) {
        null -> "автор неизвестен"
        PersonKey.OWNER -> "владелец"
        PersonKey.AGENT -> "агент"
        else -> "участник ${numbers.getOrPut(person) { numbers.size + 1 }}"
    }

    fun attribution(sender: String?, replyTo: String?, confirmed: Boolean): String = buildString {
        append(role(sender))
        if (!replyTo.isNullOrBlank()) append(" · ответ на реплику «").append(role(replyTo)).append("»")
        if (confirmed) append(" · обращение ко мне подтверждено")
    }

    fun label(line: ChatFeed.Line): ChatFeed.Line {
        if (line.isAgent) {
            val to = line.replyTo?.takeIf(String::isNotBlank) ?: return line
            return line.copy(groupRole = "Я ответил на реплику «" + role(to) + "»")
        }
        val replyTo = Coordinates.personOf(line.replyTo, null, agentKey)?.id
        return line.copy(groupRole = attribution(line.sender, replyTo, line.confirmed), replyTo = replyTo)
    }

    // Сетка в базе считает исходные подписи. На последнем шаге учитываем цену пометок,
    // сохраняя текущую реплику целиком и не открывая окно с ответа без вопроса.
    fun window(raw: ChatFeed.Window, budget: Int = ChatFeed.BUDGET_CHARS): ChatFeed.Window {
        val lines = raw.lines.map(::label)
        var chars = lines.sumOf(ChatFeed::cost)
        var first = 0
        while (first < lines.lastIndex && (chars > budget || lines[first].isAgent)) {
            chars -= ChatFeed.cost(lines[first++])
        }
        return raw.copy(lines = lines.drop(first), chars = chars)
    }
}

/**
 * Контекст текстового поручения. Текущий запрос хранится отдельно и целиком.
 * Права, запросы в сеть и решение о запуске по истории не определяются.
 * Берём последние полные строки. Если граница отрезала условие, оставляем
 * его в пределах того же бюджета согласно [ConversationConditions].
 */
internal object TaskConversation {
    const val LIMIT = 2200
    private const val HISTORY = ChatThread.HEAD_READ
    private const val PARTIAL = "Часть истории не поместилась. При сомнении уточни условие."

    private data class Row(val text: String, val authorWords: String? = null)

    /** Только текущий эпизод. Для продолжения берём слова до архивации,
     * без чтения из архива, без заголовков, вложений и служебных блоков. */
    private fun screenEpisode(
        turns: List<ConversationJournal.Turn>, now: Long, carry: ConversationJournal.Carry?,
    ): Pair<ConversationJournal.Carry?, List<ConversationJournal.Turn>> {
        val recent = turns.takeLast(HISTORY)
        val points = listOf(Episodes.Point(carry?.at)) + recent.map { Episodes.Point(it.at) } + Episodes.Point(now)
        val episodes = Episodes.number(points)
        val prior = carry?.takeIf { turns.size <= HISTORY && episodes.first() == episodes.last() }
        return prior to recent.filterIndexed { i, _ -> episodes[i + 1] == episodes.last() }
    }

    data class ScreenRequest(val content: String, val page: ConversationJournal.Page? = null)

    /**
     * Учитываем готовый вопрос вместе с подсказками и памятью. Собираем выдержки
     * только при переходе или после обрыва на пустой странице. Здесь нет записи
     * на диск. Исполнитель повторно проверит обе страницы под замком хода.
     */
    fun prepareScreen(
        journal: ConversationJournal, turns: List<ConversationJournal.Turn>, now: Long, recall: String?,
        compose: (String?) -> String,
    ): ScreenRequest {
        if (turns.isEmpty()) {
            val note = journal.carry?.let { continuation(turns, now, it).note() }
            return ScreenRequest(compose(note))
        }
        val original = compose(null)
        if (journal.shortage(original, recall) == null) return ScreenRequest(original)
        val conditions = continuation(turns, now, journal.carry)
        val carry = ConversationJournal.Carry(now, conditions.lines, conditions.skipped)
        val content = conditions.note()?.let(compose) ?: original
        return ScreenRequest(content, ConversationJournal.Page(turns, carry, original))
    }

    fun continuation(
        turns: List<ConversationJournal.Turn>, now: Long, carry: ConversationJournal.Carry?,
    ): ConversationConditions {
        val (prior, current) = screenEpisode(turns, now, carry)
        return select(prior, current.map { it.question })
    }

    private fun select(prior: ConversationJournal.Carry?, words: List<String>): ConversationConditions {
        val selected = ConversationConditions.select(prior?.words.orEmpty() + words)
        return selected.copy(skipped = selected.skipped + (prior?.skipped ?: 0))
    }

    fun screen(
        turns: List<ConversationJournal.Turn>, now: Long, notes: List<String>,
        carry: ConversationJournal.Carry? = null,
    ): String {
        val (prior, current) = screenEpisode(turns, now, carry)
        val rows = current.flatMap {
            listOf(Row(it.question, it.question), Row(it.agentContent))
        }
        return pack(rows, current.takeLast(4).size * 2, notes, prior)
    }

    /** Вызов только для одной ветки. Последняя строка — само поручение. */
    fun telegram(
        lines: List<ChatFeed.Line>, author: String?, installedAt: Long?, promises: String?,
    ): String {
        val read = lines.filter { it.isAgent || it.modelReads }.takeLast(HISTORY + 1)
        val request = read.lastOrNull() ?: return ""
        val episodes = ChatFeed.conversations(read.map { it.at }, installedAt)
        val known = !author.isNullOrBlank() && request.addressed && !request.isAgent && !request.isBot && request.sender == author
        val rows = read.dropLast(1).mapIndexedNotNull { i, line ->
            if (episodes[i] != episodes.last()) return@mapIndexedNotNull null
            val words = line.text.takeIf { known && !line.isAgent && !line.isBot && line.addressed && line.sender == author }
            val name = if (line.isAgent) "агент" else line.displayed
            Row("$name: ${line.text}", words)
        }
        return pack(rows, 5, listOfNotNull(promises))
    }

    /** Пересчитываем после каждого вытеснения. Число шагов ограничено
     * последними четырьмя ходами приложения или пятью строками Telegram. */
    private fun pack(
        rows: List<Row>, count: Int, notes: List<String>, prior: ConversationJournal.Carry? = null,
    ): String {
        val start = (rows.size - count).coerceAtLeast(0)
        for (i in start..rows.size) {
            val conditions = select(prior, rows.take(i).mapNotNull { it.authorWords })
            val text = buildList {
                conditions.note()?.let { add(it) }
                if (i > start) add(PARTIAL)
                for (j in i until rows.size) if (rows[j].text.isNotBlank()) add(rows[j].text)
            }
            if (text.sumOf { it.length + 1L } > LIMIT + 1L) continue
            val context = text.joinToString("\n")
            val extra = notes.filter { it.isNotBlank() }.joinToString("\n")
            return if (extra.length + context.length + 1 <= LIMIT)
                listOf(extra, context).filter(String::isNotBlank).joinToString("\n") else context
        }
        return PARTIAL
    }
}
