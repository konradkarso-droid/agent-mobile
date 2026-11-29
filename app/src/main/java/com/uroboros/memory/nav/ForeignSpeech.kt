package com.uroboros.memory.nav

import com.uroboros.memory.Sentences

/**
 * Чья речь в предложении — ось спектрометра рядом с видом предложения
 * (memory.SentenceKind) и лицом (PersonForm). Чистая логика.
 *
 * ЗАЧЕМ. Владелец пересказывает агенту чужие слова: вставляет реплику
 * Клода с подписью, передаёт, что сказала мама. Всё, что пришло с экрана,
 * считается сказанным им (Coordinates.speakerOf — кто набрал), и без разбора
 * чужое «я» легло бы как его: «Клод: я тоже программа» попало бы в его
 * портрет, могло бы переписать его имя или снять его запись о себе (граница —
 * [ownSentences]). Отличить нужно по смыслу — это вид предложения, а не
 * подпись по форме: «Клод сказал, что я хорошо объясняю» и «Клод написал:
 * «я хорошо объясняю»» оба про Клода, но «я» в них разное.
 *
 * ВИДЫ ([Kind]) — как их размечает владелец:
 *  - [Kind.OWN] — его речь, в том числе «я говорил», «ты сказал»: ссылка на
 *    сказанное в разговоре — тоже его слова;
 *  - [Kind.DIRECT] — говорит другой, его голосом: подпись «Клод: …»,
 *    «Передаю слова Клода: …» в начале. Рамки владельца нет;
 *  - [Kind.REPORTED] — пересказ: рамка владельца с глаголом речи или мнения
 *    («Мама говорит, что…», «по словам Дениса…», «Мама сказала: «…»»).
 *    Цитата внутри рамки — голос того, кого цитируют, рамка — голос владельца;
 *  - [Kind.TEXT_QUOTE] — цитата текста, а не реплика собеседника: правило,
 *    поговорка, фраза для оценки.
 *
 * ГОЛОСА ([Result.voices]) — главное для потребителей: чьё «я» в каком куске.
 * Голос с `speaker = null` — владелец. В пересказе без кавычек («Мама
 * говорит, что я похудел») голос один, владельца: «я» там — он.
 *
 * ГЛАГОЛ РЕШАЕТ, РЕЧЬ ЭТО ИЛИ СОБЫТИЕ. Пересказ — только при глаголах речи и
 * мнения ([SPEECH_VERBS]) и с «что», двоеточием или кавычками после них.
 * «Сосед жалуется, что я шумлю», «Друг согласился» — рассказ владельца о
 * событии, его речь. «Большинство считает успехом…» без «что» — его
 * рассуждение. Если перед глаголом стоит «я» или «ты» («Ты вчера сказал,
 * что…», «Я сказал Клоду, что…») — это ссылка на сказанное в разговоре.
 *
 * ПОДПИСЬ ДЕЙСТВУЕТ НА ВСЮ ЗАПИСЬ ([ofRecord]). Реплика, вставленная под
 * «Клод:», — несколько предложений одного голоса; рамка «Пишет Клод, передаю
 * дословно:» — тоже, всё после неё. Ярлык — не подпись: «Итог:», «Важно:»,
 * «Вопрос:» ([LABELS]) — слова владельца.
 *
 * ПОДПИСЬ ИЗ ДВУХ СЛОВ — ТОЖЕ ПОДПИСЬ («Анна Мария: …»), если каждое слово
 * может быть говорящим и первое — не ярлык ([isSpeakerName]): имена в
 * телеграме составные, и без этого правила чужие слова с ними лежали бы без
 * подписи — чужое «я» шло бы своими словами. Три и больше слов — не подпись
 * (заголовки вставленных текстов).
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - по словам, без разбора по ролям: подлежащее пересказа — слово прямо перед
 *    глаголом речи; «Вчера Клод мне сказал, что…» отдаст имя «мне»;
 *  - заголовок вставленного документа («Сводка обсуждения…») — цитата текста
 *    для владельца, а здесь — его речь: признака у заголовка нет;
 *  - имя говорящего — как написано, только родительный после «слова»
 *    («Передаю слова Клода») приводится к именительному отбрасыванием «а»;
 *    «Клоду», «Клодом» одним именем с «Клод» не считаются;
 *  - «Говорят, что…» без подлежащего — пересказ с говорящим «кто-то»;
 *  - подпись — слово с заглавной перед двоеточием в начале, если оно не ярлык
 *    и может быть говорящим ([isSpeakerWord]); без загруженного словаря
 *    «Купил: молоко, хлеб» прочтётся как реплика говорящего «Купил».
 *
 * Область, где сверено: слепая разметка владельцем 38 предложений (живые из
 * его памяти и сочинённые по их образцу; в тесте живые заменены такими же по
 * строению, без личного); расходятся 2 — «Это ты сказал. Разве
 * нет?» (у владельца «не ясно») и заголовок документа. На всей памяти
 * владельца (481 запись его слов) чужой голос найден ровно в семи записях,
 * вставленных от Клода, и ни в одной другой. Перепроверять тем же набором
 * (тест ForeignSpeechTest) при любой правке правил.
 */
object ForeignSpeech {

    enum class Kind { OWN, DIRECT, REPORTED, TEXT_QUOTE }

    /** Кусок предложения и чей он; `speaker = null` — владелец. */
    data class Voice(val text: String, val speaker: String?)

    /**
     * Вид предложения, говорящий (для [Kind.DIRECT] и [Kind.REPORTED]),
     * уверенность и голоса по кускам.
     */
    data class Result(val kind: Kind, val speaker: String?, val sure: Boolean, val voices: List<Voice>)

    /**
     * Глаголы речи и мнения — начала слов. Объявленный список, не
     * подобранный; дополняется здесь и только здесь.
     */
    val SPEECH_VERBS = listOf(
        "говорит", "говорил", "сказал", "сказала", "пишет", "писал", "написал", "считает", "считал",
        "думает", "утверждает", "утверждал", "ответил", "ответила", "сообщил", "уверяет", "полагает",
        "говорят", "пишут", "считают",
    )

    /** Ярлыки в начале строки, которые не подпись говорящего. Объявленные. */
    val LABELS = setOf(
        "итог", "итого", "важно", "вопрос", "ответ", "внимание", "задача", "пример", "примечание",
        "правило", "кстати", "совет", "смысл", "суть", "цитата", "заметка", "напоминание", "план",
        "предложение", "текст", "фраза", "слово", "строка", "пункт", "часть", "шаг", "тема", "порядок",
    )

    /** Слова, при которых кавычки — цитата текста, а не реплика. Объявленные. */
    val TEXT_MARKS = listOf("фраз", "правил", "цитат", "поговорк", "пословиц", "звучит", "выражени", "девиз")

    /** Разбор одного предложения. */
    fun of(sentence: String): Result {
        val s = sentence.trim()
        // 1. Подпись в начале: «Клод: …», «Анна Мария: …», «Пишет Денис: …»,
        //    «Передаю слова Клода: …».
        SIGNATURE.matchEntire(s)?.let { m ->
            val lead = m.groupValues[1]
            val name = m.groupValues[2]
            val rest = m.groupValues[3]
            if (!isSpeakerName(name)) return ofLabelled(s, rest)
            if (fold(name) in LABELS) {
                return if (fold(name) == "цитата") Result(Kind.TEXT_QUOTE, null, true, listOf(Voice(s, null)))
                else of(rest).let { r -> if (r.kind == Kind.OWN) Result(Kind.OWN, null, true, listOf(Voice(s, null))) else r }
            }
            val speaker = if (fold(lead).contains("слова") && name.length > 3 && name.endsWith("а")) name.dropLast(1) else name
            return Result(Kind.DIRECT, speaker, true, listOf(Voice(rest, speaker)))
        }
        val folded = fold(s)
        // 2. Цитата текста: правило, фраза, поговорка; «как говорил дед, …» без «что».
        if (TEXT_MARKS.any { folded.contains(it) } && QUOTE.containsMatchIn(s))
            return Result(Kind.TEXT_QUOTE, null, true, listOf(Voice(s, null)))
        if (TEXT_MARKS.any { folded.contains(it) } && s.contains(':'))
            return Result(Kind.TEXT_QUOTE, null, false, listOf(Voice(s, null)))
        if (SAYING.containsMatchIn(folded) && !folded.contains(" что "))
            return Result(Kind.TEXT_QUOTE, null, false, listOf(Voice(s, null)))
        // 3. Цитата, потом рамка: «„Я устал“, — сказал Пётр».
        QUOTE_THEN_FRAME.find(s)?.let { m ->
            if (isSpeechVerb(m.groupValues[2])) {
                val speaker = m.groupValues[3]
                val frame = s.substring(s.indexOf(m.groupValues[1]) + m.groupValues[1].length).trimStart('»', '"', '“')
                return Result(Kind.REPORTED, speaker, true, listOf(Voice(m.groupValues[1], speaker), Voice(frame, null)))
            }
        }
        // 4. Рамка с двоеточием: «Мама сказала: «я приеду»», «Пишет Клод, передаю дословно: …».
        FRAME_COLON.matchEntire(s)?.let { m ->
            val frame = m.groupValues[1]
            val words = WORD.findAll(frame).map { it.value }.toList()
            val verbAt = words.indexOfFirst { isSpeechVerb(it) || fold(it).startsWith("передаю") }
            if (verbAt >= 0 && words.take(verbAt + 1).none { fold(it) in FIRST_SECOND }) {
                val speaker = subjectOf(words, verbAt)
                val quoted = m.groupValues[2].trim().removePrefix("«").removePrefix("\"").removeSuffix("»").removeSuffix("\"")
                return Result(Kind.REPORTED, speaker, true, listOf(Voice(frame, null), Voice(quoted, speaker)))
            }
        }
        // 5. Пересказ без кавычек: «Мама говорит, что…», «по словам Дениса…».
        BY_WORDS.find(folded)?.let { m ->
            val speaker = WORD.findAll(s.substring(m.range.first)).map { it.value }.drop(2).firstOrNull() ?: "кто-то"
            return Result(Kind.REPORTED, speaker, true, listOf(Voice(s, null)))
        }
        val words = WORD.findAll(s).map { it.value }.toList()
        val verbAt = words.indexOfFirst { isSpeechVerb(it) }
        if (verbAt >= 0) {
            val before = words.take(verbAt)
            val after = folded.substringAfter(fold(words[verbAt]))
            val hasThat = AFTER_VERB_THAT.containsMatchIn(after)
            if (hasThat && before.none { fold(it) in FIRST_SECOND }) {
                return Result(Kind.REPORTED, subjectOf(words, verbAt), true, listOf(Voice(s, null)))
            }
        }
        return Result(Kind.OWN, null, true, listOf(Voice(s, null)))
    }

    /**
     * Разбор записи по предложениям. Подпись или рамка с двоеточием в первом
     * предложении действуют на всю запись: остальные предложения — голос того
     * же говорящего (см. «ПОДПИСЬ ДЕЙСТВУЕТ НА ВСЮ ЗАПИСЬ»).
     */
    fun ofRecord(text: String): List<Result> {
        val sentences = Sentences.split(text)
        if (sentences.isEmpty()) return emptyList()
        val first = of(sentences.first())
        val carried = when {
            first.kind == Kind.DIRECT -> first.speaker
            first.kind == Kind.REPORTED && first.voices.size > 1 && first.voices.first().speaker == null -> first.speaker
            else -> null
        }
        return listOf(first) + sentences.drop(1).map { sentence ->
            if (carried != null) Result(Kind.DIRECT, carried, true, listOf(Voice(sentence, carried))) else of(sentence)
        }
    }

    /**
     * Речь записи без подписи: всё после первого двоеточия, если вся запись —
     * прямая речь одного говорящего ([ofRecord]); иначе текст как есть.
     *
     * Слова человека из канала лежат в памяти с подписью «Имя: …»
     * (gate.TgWords.memoryText), чтобы их читали чужой речью. Подпись — не
     * речь: кто говорит, а не что сказано. Проверке «что за предложение» она
     * мешает — «Nastya: Привет» по словам уже не обычай.
     *
     * Запись, где после подписи вступает другой голос или рамка владельца,
     * отдаётся как есть: снять одну подпись значило бы приписать остальное
     * первому говорящему.
     */
    fun unsigned(text: String): String {
        if (':' !in text) return text
        val read = ofRecord(text)
        val signer = read.firstOrNull()?.takeIf { it.kind == Kind.DIRECT }?.speaker ?: return text
        if (read.any { it.kind != Kind.DIRECT || it.speaker != signer }) return text
        return text.substringAfter(':').trimStart()
    }

    /** Есть ли в записи голос не владельца. */
    fun hasForeignVoice(text: String): Boolean = ofRecord(text).any { r -> r.voices.any { it.speaker != null } }

    /**
     * Свои ли предложения записи — по номерам, в разбивке Sentences.split (той
     * же, что у PersonForm.of, поэтому номера совпадают с его предложениями).
     *
     * ГРАНИЦА — ЗДЕСЬ, И ТОЛЬКО ЗДЕСЬ. Своё — вид [Kind.OWN]. Подпись, пересказ и
     * цитата текста — не утверждение владельца о себе: о себе решает тот, кто
     * сказал, а пересказчик — не он. Мерка одна — вид, а не голос: в «Клод
     * сказал, что я не программист» голос «я» владельца, но заявка Клода, и
     * снять по ней прежнюю запись владельца о себе нельзя. Пользуются: поправка
     * о себе (OwnCorrection), портрет (Portrait), имя (NameClaim), проверка на
     * прочность (через [allOwn], в MainActivity).
     *
     * Кто набрал запись (Coordinates.speakerOf) от этого не меняется: набрал
     * владелец, и происхождение, доверие и счётчики — его.
     *
     * Промахи — те же, что у разбора (описание объекта, «ЧЕГО НЕ УМЕЕТ»).
     * Своё, принятое за чужое, выпадает из портрета и поправки — обе записи
     * остаются, как без этой границы; восстановимо.
     */
    fun ownSentences(text: String): List<Boolean> = ofRecord(text).map { it.kind == Kind.OWN }

    /** Вся ли запись — своя речь владельца (см. [ownSentences]). */
    fun allOwn(text: String): Boolean = ofRecord(text).all { it.kind == Kind.OWN }

    /**
     * Строка прибора к реплике владельца: чья речь в ней и что из этого
     * следует. Без загруженного словаря слово с заглавной перед двоеточием
     * считается подписью (см. [isSpeakerWord]) — строка говорит и это.
     */
    fun meter(text: String): String {
        val results = ofRecord(text)
        val parts = LinkedHashSet<String>()
        for (r in results) when (r.kind) {
            Kind.OWN -> Unit
            Kind.DIRECT -> parts += "подпись — ${r.speaker}"
            Kind.REPORTED -> parts += "пересказ, говорит ${r.speaker}"
            Kind.TEXT_QUOTE -> parts += "цитата текста"
        }
        val noDictionary = if (PersonForm.lemmas == null)
            " · словарь начальных форм не загружен: слово с заглавной перед двоеточием считаю подписью" else ""
        if (parts.isEmpty()) return "Чья речь: своя$noDictionary"
        val own = results.count { it.kind == Kind.OWN }
        return "Чья речь: ${parts.joinToString(", ")} · своих предложений $own из ${results.size}" +
            " · чужие в портрет, имя и поправку о себе не идут, проверка на прочность — как не от владельца" +
            noDictionary
    }

    /**
     * Может ли слово перед двоеточием быть говорящим: имя, фамилия или
     * существительное не место («Мама:», «Агент:»). Глагол («Купил: молоко,
     * хлеб»), место («Москва: дождь») — нет. Решает словарь начальных форм
     * (PersonForm.lemmas); незнакомое словарю слово («Нортон») и любое слово
     * без загруженного словаря — говорящий.
     */
    private fun isSpeakerWord(word: String): Boolean {
        val analyses = PersonForm.lemmas?.analyze(fold(word)) ?: return true
        if (analyses.isEmpty()) return true
        return analyses.any { a ->
            "Name" in a.tags || "Surn" in a.tags || (a.partOfSpeech == "NOUN" && "Geox" !in a.tags)
        }
    }

    /**
     * Может ли ТО, ЧТО ПЕРЕД ДВОЕТОЧИЕМ, быть подписью говорящего: одно слово —
     * если может быть говорящим оно ([isSpeakerWord]); ДВА слова с заглавной —
     * если каждое может («Анна Мария:» — имя и фамилия или два имени) и первое —
     * не ярлык ([LABELS]): «Правило слов:» — слова владельца, не реплика.
     * Проверка словарём обязательна: без неё заголовок вставленного текста из
     * двух слов с заглавной («Тихий Омут:») читался бы репликой говорящего
     * «Тихий Омут», а чужие слова из канала с составным именем (gate.TgWords
     * .memoryText пишет имя, как человек записан в телеграме) — оставались бы
     * без подписи, и чужое «я» шло бы своими словами. Подпись из трёх и более
     * слов не узнаётся: составные имена длиннее двух слов в живых записях не
     * встречались, а трёхсловный заголовок — обычное дело.
     */
    private fun isSpeakerName(name: String): Boolean {
        val words = name.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when (words.size) {
            1 -> isSpeakerWord(words[0])
            2 -> fold(words[0]) !in LABELS && words.all { isSpeakerWord(it) }
            else -> false
        }
    }

    /** «Купил: молоко…» — двоеточие без говорящего: вид решает остальная часть, голос владельца. */
    private fun ofLabelled(whole: String, rest: String): Result =
        of(rest).let { r -> if (r.kind == Kind.OWN) Result(Kind.OWN, null, true, listOf(Voice(whole, null))) else r }

    private fun isSpeechVerb(word: String): Boolean {
        val w = fold(word)
        return SPEECH_VERBS.any { w.startsWith(it) }
    }

    /** Подлежащее пересказа — слово прямо перед глаголом речи (см. «ЧЕГО НЕ УМЕЕТ»). */
    private fun subjectOf(words: List<String>, verbAt: Int): String {
        val verb = fold(words[verbAt])
        // «Пишет Клод, …» — подлежащее после глагола.
        if (verbAt == 0 || verb.startsWith("пишет") && verbAt + 1 < words.size && words[verbAt + 1].first().isUpperCase())
            return words.getOrNull(verbAt + 1) ?: "кто-то"
        return words[verbAt - 1]
    }

    private fun fold(text: String): String = text.lowercase().replace('ё', 'е')

    private val FIRST_SECOND = setOf("я", "ты", "мы", "вы", "мне", "тебе")
    // Граница слова — через \p{L}, а не \b: в регулярках Java \b кириллицу
    // за буквы не считает.
    private val WORD = Regex("""[\p{L}][\p{L}\-]*""")
    private val QUOTE = Regex("""[«"„].+[»"“]""")
    private val SIGNATURE = Regex("""^((?:(?:Пишет|Передаю\s+слова|Слова)\s+)?)(\p{Lu}[\p{L}\-]{1,30}(?:\s+\p{Lu}[\p{L}\-]{1,30})?)\s*:\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
    private val FRAME_COLON = Regex("""^([^:«"„]{2,120}?):\s*(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val QUOTE_THEN_FRAME = Regex("""^[«"„](.+?)[»"“]\s*,?\s*[—–-]\s*(\p{L}+)\s+(\p{L}+)""")
    private val SAYING = Regex("""^как\s+(говорил|говорила|говорят|говаривал|сказал)\p{L}*\s+\p{L}+\s*,""")
    private val BY_WORDS = Regex("""по\s+словам\s+\p{L}+""")
    private val AFTER_VERB_THAT = Regex("""^[\s,]*(\p{L}+\s+){0,2}?что(?![\p{L}])|^\s*:""")
}
