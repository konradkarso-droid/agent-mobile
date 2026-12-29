package com.uroboros.llm

import com.uroboros.memory.SentenceKind
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.Sentences
import com.uroboros.memory.nav.PersonForm

/**
 * Эхо в ответе агента: предложение, повторяющее уже сказанное, вместо ответа.
 * Чистая логика — без Android и без состояния, чтобы закрепляться тестами.
 *
 * ЧЕТЫРЕ ВИДА, У КАЖДОГО СВОЙ ИСТОЧНИК, И СЧЁТ У НИХ РАЗДЕЛЬНЫЙ:
 *  - повтор себя — предложение ответа повторяет предложение одного из прошлых
 *    ответов агента в ленте;
 *  - петля в ответе — предложение ответа повторяет более раннее предложение
 *    ЭТОГО ЖЕ ответа (см. [LOOP_SHARE]). Повтор себя её не видит: он сверяет
 *    только с прошлыми ответами, а петля рождается внутри одного;
 *  - зеркало — предложение ответа собрано из слов одного предложения реплики
 *    владельца этого же хода: повтор его утверждения («Правильно: сегодня мы
 *    просто болтаем» на «Сегодня мы просто болтаем»), его вопрос, возвращённый
 *    назад, или его «ты», оставленное в ответе («А сейчас не вспомнишь?» →
 *    «Нет, сейчас не вспомнишь»). Ответ на вопрос его же словами и ответ на
 *    приветствие зеркалом не считаются — см. [mirrorOf];
 *  - ответ служебной строке — предложение ответа собрано из слов служебного
 *    блока реплики этого же хода (см. [serviceBlocks]).
 * Слитые в один счёт, они не дали бы увидеть, какой из них пошёл на убыль.
 * Петля к тому же — единственный вид, который растёт до потолка длины ответа:
 * штраф движка за повтор смотрит назад на десятки токенов, а круг петли из
 * перечисления записей длиннее, и к его началу штраф прошлый круг уже не
 * видит.
 *
 * ПО ПРЕДЛОЖЕНИЯМ, А НЕ ПО ОТВЕТУ ЦЕЛИКОМ. Эхо — одна фраза внутри ответа, и
 * мера схожести целых ответов на живых примерах выходила низкой — она бы
 * промолчала. Предложения режет [Sentences], слова меряет
 * [RiskTrigger.echoStems]: разбиение и основа слова у всего проекта одни.
 *
 * ЗЕРКАЛО СВЕРЯЕТСЯ С `question`, А НЕ С `userContent`. В реплике целиком лежат
 * процитированные записи памяти, и они раздули бы совпадение: пересказ записи
 * — законный ответ, а не эхо. Ход, начатый агентом (пустой `question`),
 * зеркала не имеет — отражать было нечего.
 *
 * СЧЁТ ИДЁТ ПО ЛЕНТЕ, из её ходов: так он переживает перезапуск вместе с
 * лентой и не хранит своего состояния.
 *
 * ЧЕГО НЕ УМЕЕТ. Сравнение по основам слов, а не по смыслу: перефраз без общих
 * слов не ловится; законный пересказ с общими словами («ты спросил про
 * рубанок — …») ловится ложно. Поэтому это только прибор для человека (строка
 * «Эхо:»): в запрос к модели ничего из него не идёт — почему, см.
 * [ConversationJournal.composeUserContent].
 */
object EchoCheck {

    // Три числа ниже — объявленные, не подобранные. Сравнение по основам, не по
    // смыслу; перепроверять по строке «Эхо:». Порог ответа служебной строке
    // и длина её показа — ниже, у [SERVICE_SHARE].

    /**
     * Сколько основ должно быть в предложении ответа, чтобы оно учитывалось.
     * Из одной основы («Помню.») повтор неотличим от короткого ответа по делу.
     */
    const val MIN_STEMS = 2

    /** Какая доля основ предложения должна найтись в том, с чем сверяем. */
    const val MIN_SHARE = 0.8

    /** Со сколькими прошлыми ответами агента сверяется повтор себя. */
    const val EARLIER_ANSWERS = 3

    /** Те же ходы, что у модели. Номера исходные, чтобы повторная попытка
     * сняла именно скопированный ход даже после восстановления старой ленты. */
    internal fun recentIndices(history: List<ConversationJournal.Turn>, before: Int = history.size): List<Int> =
        (before - 1 downTo 0).asSequence().filterNot { history[it].isLegacyHome }
            .take(EARLIER_ANSWERS).toList().asReversed()

    /**
     * Какую долю основ ответа должны нести повторённые или отражённые
     * предложения, чтобы ответ перехватывался второй попыткой
     * ([EchoIntercept], зеркало — [mirrorToIntercept]). Объявленное число, не
     * подобранное, проверено по выгрузке: с ним из 24 перехваченных ответов
     * переставали перехватываться короткие подтверждения внутри ответа по делу
     * («Понял, Клод — агент.», «Сейчас всё в порядке.»), а целые копии прошлого
     * ответа перехватывались по-прежнему. Строка «Эхо:» показывает и
     * предложения ниже доли — она прибор, а не решение.
     */
    const val INTERCEPT_SHARE = 0.5

    /**
     * Какая доля основ предложения должна найтись в одном более раннем
     * предложении того же ответа, чтобы это была петля. Выше [MIN_SHARE]
     * намеренно: строки записей с подписью («С твоих слов в прошлом разговоре,
     * на днях: …») делят между собой почти все основы подписи, и при 0.8
     * перечисление РАЗНЫХ записей подписями ловилось как петля. Объявленное
     * число, проверенное на 295 ответах агента одной памяти (лента и архив,
     * ответы стенда на модели 3B): при 0.9 поймано 4 — три настоящие петли и
     * одна цитата, названная в ответе дважды; при 1.0 — те же 4. Перепроверять
     * по части «петля в ответе» строки «Эхо:»: ловит перечисление разных
     * записей — поднимать; пропускает видимую петлю — опускать, но не до
     * [MIN_SHARE].
     */
    const val LOOP_SHARE = 0.9

    /**
     * Какая доля основ предложения ответа должна найтись в служебном блоке.
     * Ниже порога зеркала ([MIN_SHARE]) намеренно: ошибаться здесь можно в
     * сторону лишнего. Прибор только показывает, а в своей речи агента
     * ([echoesService]) лишнее значит одну выпавшую из поиска фразу — дешевле,
     * чем подсказка, вернувшаяся модели как «я говорил».
     *
     * Живой пример — ответ «Понял, повторил слова пользователя.» на блок «В
     * прошлом ответе ты повторил слова пользователя вместо своих.»: основ в
     * ответе четыре, в блоке нашлись три («понял» — нет), доля 0.75. Порог
     * зеркала 0.8 его пропустил бы. 0.6 — объявленное число, не подобранное:
     * пример проходит с запасом на ещё одно своё слово в предложении из пяти
     * основ. Проверено на одном этом примере (EchoCheckTest). Перепроверять
     * по третьей части строки «Эхо:»: если там часто стоит пересказ по делу,
     * поднимать, но не выше 0.75 — иначе перестанет ловиться сам пример.
     */
    const val SERVICE_SHARE = 0.6

    /**
     * Сколько знаков начала служебного блока показывать в строке «Эхо:» —
     * объявленное число: строка одна, блок бывает в несколько предложений.
     */
    const val SERVICE_HEAD_CHARS = 40

    /**
     * Что поймано в одном ответе: предложения ответа, как они стоят в нём, или
     * null — не поймано. [serviceBlock] — служебный блок, на который пришёлся
     * [serviceReply], целиком; оба null или оба нет. Цитаты — только для
     * человека на экране: в запрос к модели они не идут (см.
     * [ConversationJournal.composeUserContent]).
     */
    data class Result(
        val selfRepeat: String?,
        val mirror: String?,
        val serviceReply: String? = null,
        val serviceBlock: String? = null,
        /** Первое предложение, повторившее более раннее в этом же ответе. */
        val loop: String? = null,
        /** Номер [loop] среди предложений ответа, с единицы; null — петли нет. */
        val loopAt: Int? = null,
        val requested: Boolean = false,
    ) {
        // Петля сюда не входит: [any] — про эхо чужого или прошлого, а петля
        // — про сам ответ, и счёт у неё свой.
        val any: Boolean get() = selfRepeat != null || mirror != null || serviceReply != null
    }

    /**
     * Эхо в ответе последнего хода ленты, или null — ходов нет.
     *
     * Меряется ПЕРВЫЙ ответ хода: при перехвате ([EchoIntercept]) — отброшенный
     * (`rejected`), а не тот, что лёг на его место. Иначе перехват стирал бы
     * с экрана ровно то, что ловит, и частота повторов модели стала бы не
     * видна. Прошлые ответы — те, что видела модель (`agentContent`).
     *
     * @param turns ходы ленты от старых к новым.
     */
    fun ofLast(turns: List<ConversationJournal.Turn>): Result? {
        val index = turns.indexOfLast { !it.isLegacyHome }
        val last = turns.getOrNull(index) ?: return null
        val earlier = recentIndices(turns, index).map { turns[it].agentContent }
        val answer = last.rejected ?: last.agentContent
        val result = check(answer, last.question, earlier, serviceBlocks(last))
        val requested = EchoIntercept.screenTarget(turns.getOrNull(index - 1), last.question, last.at ?: return result)
        return if (EchoIntercept.exact(answer, requested)) result.copy(requested = true) else result
    }

    /**
     * Служебные блоки реплики хода: всё, что собрано в `userContent` помимо
     * речи владельца и строк записей, — пометка об опоре, строка состояния,
     * предложение спросить о сне, сверка, строка хода, начатого агентом.
     *
     * КАК ОТДЕЛЯЮТСЯ, и почему не делением на блоки сразу: и вопрос, и запись
     * могут сами содержать пустую строку (запись — сохранённая речь владельца),
     * и деление по ней разрезало бы их на куски, похожие на служебные.
     *  - Вопрос снимается с КОНЦА реплики: [ConversationJournal.composeUserContent]
     *    всегда ставит его последним блоком. Пустой вопрос (ход начат агентом)
     *    ничего не снимает — вся реплика служебная.
     *  - Записи вынимаются из остатка по своим готовым строкам из
     *    [ConversationJournal.Turn.records]: там лежат ровно те строки записей
     *    и снов, что склеены в блок записей, а новые на этом ходе — их часть.
     *    Длинные вынимаются первыми, чтобы короткая, лежащая внутри длинной,
     *    не оставила от неё обрывков.
     *  - Остаток делится по пустой строке; пустые куски (бывший блок записей,
     *    от которого остались одни переводы строк) отбрасываются.
     * Внутри служебных блоков готовых строк записей нет: сверка говорит о
     * записях их текстами без провенанса и кавычек (см. `DisputeNotice`), а
     * не готовыми строками.
     */
    fun serviceBlocks(turn: ConversationJournal.Turn): List<String> =
        serviceBlocks(turn.userContent, turn.question, turn.records.map { it.text })

    /** То же для хода архива, где записи — только тексты (JournalStore.recordTexts). */
    fun serviceBlocks(userContent: String, question: String, recordTexts: List<String>): List<String> {
        var rest = userContent
        if (question.isNotEmpty()) rest = rest.removeSuffix(question)
        for (record in recordTexts.filter { it.isNotEmpty() }.sortedByDescending { it.length }) {
            rest = rest.replace(record, "")
        }
        return rest.split(BLANK_LINE).map { it.trim() }.filter { it.isNotEmpty() }
    }

    /**
     * Предложение собрано из слов одного служебного блока — та же мера, что у
     * части «ответ служебной строке» в [check]. Для своей речи агента
     * (memory.nav.OwnSpeech): такое предложение — повтор подсказки, а не его
     * слова. Короче [MIN_STEMS] основ — не повтор: из одной основы не судить.
     */
    fun echoesService(sentence: String, serviceBlocks: List<String>): Boolean {
        val stems = RiskTrigger.echoStems(sentence)
        if (stems.size < MIN_STEMS) return false
        return serviceBlocks.any { block ->
            val blockStems = RiskTrigger.echoStems(block)
            blockStems.isNotEmpty() && covered(stems, blockStems, SERVICE_SHARE)
        }
    }

    private val BLANK_LINE = Regex("\\n\\s*\\n")

    /**
     * Эхо в одном ответе.
     *
     * Петля ЧЕГО НЕ УМЕЕТ: повтор другими словами не ловится, как и у прочих
     * видов. Ловит она и законный повтор — цитату, названную в ответе дважды
     * («правило «…»» во вступлении и в списке): по словам их не различить.
     * Поэтому сама по себе петля — только прибор.
     *
     * Ответ служебной строке ЧЕГО НЕ УМЕЕТ: ловит только совпадение слов, а
     * не пересказ своими словами («Понял, отвечу по-своему» на пометку об
     * эхе не поймается). Служебный блок, похожий по словам на вопрос, даст
     * двойной счёт: одно предложение встанет и зеркалом, и ответом служебной
     * строке — разводить их здесь нечем.
     *
     * @param question реплика владельца этого хода; пустая — ход начат агентом.
     * @param earlierAnswers прошлые ответы агента, с которыми сверяется повтор себя.
     * @param serviceBlocks служебные блоки реплики этого хода (см. [serviceBlocks]).
     */
    fun check(
        answer: String,
        question: String,
        earlierAnswers: List<String>,
        serviceBlocks: List<String> = emptyList(),
    ): Result {
        val earlierSentences = earlierAnswers
            .flatMap { Sentences.split(it) }
            .map { RiskTrigger.echoStems(it) }
            .filter { it.isNotEmpty() }
        val serviceStems = serviceBlocks.map { it to RiskTrigger.echoStems(it) }.filter { it.second.isNotEmpty() }

        var selfRepeat: String? = null
        val mirror = mirrorOf(answer, question)
        var serviceReply: String? = null
        var serviceBlock: String? = null
        var loop: String? = null
        var loopAt: Int? = null
        // Предложения этого ответа, уже пройденные, — для петли.
        val ownEarlier = ArrayList<Set<String>>()
        for ((index, sentence) in Sentences.split(answer).withIndex()) {
            val stems = RiskTrigger.echoStems(sentence)
            if (stems.size < MIN_STEMS) continue
            // Одно более раннее предложение, а не все его слова вместе — как у
            // повтора себя.
            if (loop == null && ownEarlier.any { covered(stems, it, LOOP_SHARE) }) {
                loop = sentence
                loopAt = index + 1
            }
            ownEarlier.add(stems)
            // Одно предложение одного прошлого ответа, а не все их слова вместе:
            // слова, рассыпанные по трём ответам, — это не повтор фразы.
            if (selfRepeat == null && earlierSentences.any { covered(stems, it, MIN_SHARE) }) {
                selfRepeat = sentence
            }
            // Один блок, а не все служебные слова вместе — по той же причине.
            if (serviceReply == null) {
                serviceStems.firstOrNull { covered(stems, it.second, SERVICE_SHARE) }?.let {
                    serviceReply = sentence
                    serviceBlock = it.first
                }
            }
        }
        return Result(selfRepeat, mirror, serviceReply, serviceBlock, loop, loopAt)
    }

    /**
     * Слова согласия, которые не считаются при мере зеркала. Модель начинает с
     * них пересказ реплики («Правильно: …», «Понял: …»), и одно такое своё слово
     * опускало долю общих основ ниже [MIN_SHARE]: «Правильно: сегодня мы просто
     * болтаем» — три основы из четырёх, 0.75. Без них остаётся то, что
     * пересказано. Объявленный список, не подобранный: слова, которыми
     * подтверждают сказанное. Слова отказа («нет») в нём нет: «нет» меняет
     * смысл повторённого, а не подтверждает его.
     */
    val AGREEMENT_WORDS: Set<String> = stemsOf(
        "правильно", "верно", "понял", "поняла", "помню", "хорошо", "действительно",
        "точно", "конечно", "именно", "согласен", "ясно",
    )

    /**
     * Слова обычая — приветствия, прощания, благодарности (словарь один, у
     * SentenceKind, «ОБЫЧАЙ»). Предложение владельца, все основы которого
     * отсюда («Доброй тебе ночи», «Доброе утро»), отвечается теми же словами, и
     * это не эхо, а обычай.
     */
    val GREETING_WORDS: Set<String> =
        stemsOf(*(SentenceKind.SOCIAL_MARKS + SentenceKind.SOCIAL_COMPANIONS).toTypedArray())

    private fun stemsOf(vararg words: String): Set<String> =
        words.flatMapTo(HashSet()) { RiskTrigger.echoStems(it) }

    /**
     * Первое предложение ответа, отражающее реплику владельца, или null.
     *
     * МЕРА — та же, что у прочих видов эха: основы [RiskTrigger.echoStems],
     * доля [MIN_SHARE], не меньше [MIN_STEMS] основ; только из основ ответа
     * сначала убираются [AGREEMENT_WORDS]. Сверка — с ОДНИМ предложением
     * реплики, а не со всеми её словами вместе: слова, собранные из разных
     * предложений, — это не пересказ фразы (то же правило у повтора себя).
     *
     * ЗЕРКАЛО — ТРИ СЛУЧАЯ:
     *  - предложение ответа само вопрос («Что нового у тебя сегодня?» на «Что у
     *    тебя нового сегодня?») — агент вернул вопрос назад;
     *  - отражено утверждение владельца, кроме приветствия ([GREETING_WORDS]) —
     *    повтор вместо ответа, в том числе подтверждение повтором и чужое «я»
     *    («У меня — ничего особенного» на те же слова владельца);
     *  - отражён вопрос, и «ты» вопроса осталось в ответе: и там и там есть
     *    второе лицо ([PersonForm.ofSentence]) — «Нет, сейчас не вспомнишь» на
     *    «А сейчас не вспомнишь?».
     * Ответ на вопрос его же словами («В сутках 24 часа» на «Сколько часов в
     * сутках?», «Ты — Иван» на «Кто я?») — не зеркало: слова вопроса и есть
     * слова ответа.
     *
     * ЧЕГО НЕ УМЕЕТ:
     *  - смысла не видит: перефраз без общих основ не ловится;
     *  - повтор, о котором просили («повтори за мной», «разбери предложение на
     *    части»), ловится как зеркало — просьбу оно не читает;
     *  - утверждение владельца, на которое законно ответить его словами
     *    (продолжение его же перечня), ловится так же;
     *  - «ты» в ответе на вопрос с «ты» бывает и законным («Ты спросил — я
     *    отвечу»), если остальные основы собраны из вопроса.
     * Ход, начатый агентом (пустой `question`), зеркала не имеет.
     */
    fun mirrorOf(answer: String, question: String): String? {
        if (question.isBlank()) return null
        val owner = Sentences.split(question)
            .map { it to RiskTrigger.echoStems(it) }
            .filter { it.second.isNotEmpty() }
        if (owner.isEmpty()) return null
        for (sentence in Sentences.split(answer)) {
            val stems = RiskTrigger.echoStems(sentence) - AGREEMENT_WORDS
            if (stems.size < MIN_STEMS) continue
            val (ownerSentence, ownerStems) = owner.firstOrNull { covered(stems, it.second, MIN_SHARE) } ?: continue
            if (sentence.trimEnd().endsWith("?")) return sentence
            val ownerAsked = ownerSentence.trimEnd().endsWith("?")
            if (!ownerAsked) {
                if (ownerStems.all { it in GREETING_WORDS }) continue
                return sentence
            }
            val second = PersonForm.Person.SECOND
            if (second in PersonForm.ofSentence(sentence) && second in PersonForm.ofSentence(ownerSentence)) return sentence
        }
        return null
    }

    /**
     * Доля основ ответа [answer], которую несут предложения [picked] (из того
     * же ответа). Считаются только предложения не короче [MIN_STEMS] основ —
     * как в [check]: из одной основы повтор не судят. Пустой ответ — ноль.
     */
    fun share(answer: String, picked: List<String>): Double {
        val all = Sentences.split(answer).map { RiskTrigger.echoStems(it) }.filter { it.size >= MIN_STEMS }.flatten().toSet()
        if (all.isEmpty()) return 0.0
        val got = picked.flatMapTo(HashSet()) { RiskTrigger.echoStems(it) }
        return all.count { it in got }.toDouble() / all.size
    }

    /**
     * Зеркало, ради которого ответ перехватывается: первое отражённое
     * предложение, если отражённые вместе несут не меньше [INTERCEPT_SHARE]
     * основ ответа; иначе null. Ответ на реплику её же словами в одном
     * предложении из нескольких — не зеркало ответа, а разговор о том же.
     */
    fun mirrorToIntercept(answer: String, question: String): String? {
        val first = mirrorOf(answer, question) ?: return null
        val mirrored = Sentences.split(answer).filter { mirrorOf(it, question) != null }
        return if (share(answer, mirrored) >= INTERCEPT_SHARE) first else null
    }

    /**
     * Предложения ответа агента, которые — его собственная речь, а не чужие
     * слова. Для места поиска «своя речь» (memory.nav.OwnSpeech).
     *
     * ЧЕМ ОТЛИЧАЕТСЯ ОТ [check]. Та же мера — разбиение [Sentences], основы
     * [RiskTrigger.echoStems], доля [MIN_SHARE], не меньше [MIN_STEMS] основ, —
     * но другой вопрос. Прибору эха пересказ записи — законный ответ, а не эхо,
     * и он сверяет только с `question`. Здесь пересказ записи и эхо реплики —
     * одинаково не своё: это слова владельца («Сегодня я отдыхаю — выходной»),
     * и в «своей речи» они вернули бы чужое лицо. Поэтому предложение не своё,
     * если оно собрано из слов реплики владельца этого хода или из слов одной
     * из записей, поданных в этот ход.
     *
     * Предложение короче [minStems] основ своим не считается. По умолчанию это
     * [MIN_STEMS]: из одной основы («Помню.») не отличить свою речь от чужой, а
     * искать по нему нечего. Доске обещаний (memory.desk.Promises) искать по
     * предложению не нужно, а короткое «Запомню.» — частая форма обещания,
     * поэтому она берёт и одну основу.
     *
     * ЧЕГО НЕ УМЕЕТ: пересказ записи своими словами останется «своим».
     */
    fun ownSentences(answer: String, question: String, records: List<String>, minStems: Int = MIN_STEMS): List<String> {
        val questionStems = if (question.isBlank()) emptySet() else RiskTrigger.echoStems(question)
        val recordStems = records.map { RiskTrigger.echoStems(it) }.filter { it.isNotEmpty() }
        return Sentences.split(answer).filter { sentence ->
            val stems = RiskTrigger.echoStems(sentence)
            stems.size >= minStems &&
                !(questionStems.isNotEmpty() && covered(stems, questionStems, MIN_SHARE)) &&
                recordStems.none { covered(stems, it, MIN_SHARE) }
        }
    }

    /**
     * Строка прибора «Эхо:» к последнему ответу. Печатается всегда: «нет»
     * должно отличаться от «не считалось».
     */
    fun meter(result: Result?): String {
        if (result == null) return "Эхо: ответа ещё нет"
        val repeat = if (result.requested) "дословно по просьбе" else say(result.selfRepeat)
        return "Эхо: повтор себя — $repeat · зеркало — ${say(result.mirror)}" +
            " · ответ служебной строке — ${sayService(result.serviceReply, result.serviceBlock)}" +
            " · петля в ответе — ${sayLoop(result.loop, result.loopAt)}"
    }

    private fun sayLoop(sentence: String?, at: Int?): String =
        if (sentence == null || at == null) "нет" else "с предложения $at «$sentence»"

    private fun say(sentence: String?): String = if (sentence == null) "нет" else "«$sentence»"

    // Блок показывается началом и в одну строку: переводы строк внутри него
    // разорвали бы строку прибора.
    private fun sayService(sentence: String?, block: String?): String {
        if (sentence == null || block == null) return "нет"
        val flat = block.replace(Regex("\\s+"), " ")
        val head = if (flat.length > SERVICE_HEAD_CHARS) flat.take(SERVICE_HEAD_CHARS) + "…" else flat
        return "«$sentence» → «$head»"
    }

    // Деление, а не умножение порога: частное 4/5 округляется в то же число,
    // что и запись 0.8, и ровно пороговая доля проходит.
    private fun covered(stems: Set<String>, source: Set<String>, share: Double): Boolean =
        stems.count { it in source }.toDouble() / stems.size >= share
}
