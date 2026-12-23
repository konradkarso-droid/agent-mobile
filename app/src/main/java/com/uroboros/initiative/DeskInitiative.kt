package com.uroboros.initiative

import com.uroboros.memory.desk.Promises
import com.uroboros.memory.dream.CuriosityFollowUp
import com.uroboros.memory.dream.Gaps
import com.uroboros.memory.dream.SelfClaim

/**
 * Один повод на событие экрана. Сверка прошлых слов раньше нового поиска.
 * Совпадение основ не доказывает ошибку, а глагол в будущем — наличие долга.
 * Ни один выбор не является сообщением, разрешением на действие или фактом памяти.
 */
internal object DeskInitiative {
    enum class Kind(val title: String) {
        RECALL("Сравнить ответ с прежней репликой"),
        CLAIM("Проверить слова агента о себе"),
        GAP("Проверить пробел в локальном индексе"),
        PROMISE("Сверить обещание"),
        CURIOSITY("Посмотреть связь между записями"),
        TEST_CHANGE("Оценить предложение по тесту"),
    }

    data class Offer(
        val kind: Kind, val identity: String, val detail: String,
        val query: String? = null, val promise: Promises.Promise? = null,
        val check: CuriosityFollowUp.Check? = null,
    )

    data class Reply(
        val turn: Gaps.Turn,
        val before: List<Gaps.Gap>?,
        val searchAllowed: Boolean,
        val unsupported: SelfClaim.Unsupported? = null,
    )

    // Учитываем новое признание на последнем ходе. Весь архив уже разобран
    // при подготовке ответа. При сбое чтения не считаем пробел новым.
    private fun admission(reply: Reply): Offer? {
        val before = reply.before ?: return null
        val gap = Gaps.of(listOf(reply.turn)).singleOrNull() ?: return null
        if (gap.aboutOwner || gap.subject.isEmpty()) return null
        val id = gap.subject.sorted().joinToString(" ")
        val old = before.firstOrNull { it.subject == gap.subject && !it.aboutOwner }
        val answer = old?.closedBy
        if (answer != null) return Offer(Kind.RECALL, "$id\n$answer",
            "Раньше вы сказали «${brief(answer)}».\n\nСейчас агент ответил «${brief(gap.admission)}».\n\n" +
                "Тема совпала. Стоит проверить, был ли в той реплике ответ.")
        if (!reply.searchAllowed || gap.state != Gaps.State.OPEN ||
            (old != null && old.state != Gaps.State.OPEN)) return null
        return Offer(Kind.GAP, id,
            "Агент ответил «${brief(gap.admission)}».\n\nМожно сверить с сохранёнными страницами без сети.",
            query = gap.question)
    }

    fun choose(
        reply: Reply?, promises: List<Promises.Promise>, curiosity: String?, now: Long,
        offered: (Promises.Promise) -> Boolean = { false },
    ): Offer? {
        if (reply != null) {
            val found = admission(reply)
            if (found?.kind == Kind.RECALL) return found
            reply.unsupported?.let {
                return Offer(Kind.CLAIM, it.claim.sentence,
                    "В предыдущем ответе «${brief(it.claim.sentence)}».\n\nВ доступной памяти не нашлось опоры. " +
                        "Проверьте источник перед тем, как полагаться на эти слова.")
            }
            if (found != null) return found
        }
        // Только последнее личное обещание. Повторный вход не выталкивает
        // одно за другим все старые обещания с доски.
        val promise = promises.firstOrNull { it.to == null && !it.together && !it.asked.isNullOrBlank() }
        if (promise != null && now - promise.at in CuriosityFollowUp.MIN_AGE_MS..Promises.TERM_MS &&
            !offered(promise)) {
            return Offer(Kind.PROMISE, promise.at.toString(),
                "Вы написали «${brief(promise.asked.orEmpty())}».\n\nАгент ответил «${brief(promise.sentence)}».\n\n" +
                    "По этой записи нельзя определить, исполнено ли обещание.", promise = promise)
        }
        return curiosity?.let { Offer(Kind.CURIOSITY, it, "Проверьте, есть ли связь. Это гипотеза агента.") }
    }

    /** Уже выбранная сверка, обещание или связь важнее новой гипотезы.
     * Читаем граф только после проверки темы и допуска, один раз за ход. */
    suspend fun suggestTest(
        text: String, previous: String?, recent: List<String>, weight: (CuriosityFollowUp.Check) -> Int,
        evidence: suspend (String, String) -> com.uroboros.project.ProjectStudy.TestChange?,
    ): Offer? {
        val topic = CuriosityFollowUp.interest(text, previous, recent, weight) ?: return null
        val found = evidence(topic.owner, topic.helper) ?: return null
        return Offer(Kind.TEST_CHANGE, found.identity, found.detail + topic.example +
            " Это гипотеза. Код не менял, тест не запускал.", check = topic)
    }

    /** Отметка владельца об одном конкретном обещании. Общее согласие, пересказ,
     * вопрос и отрицание исполнения ничего не закрывают. */
    enum class Resolution(val answer: String) {
        CONFIRMED("Спасибо, отмечу, что по твоим словам я это уже сделал."),
        RELEASED("Понял, это больше не требуется. Снимаю обещание с доски."),
    }

    fun resolution(reply: String): Resolution? {
        val text = com.uroboros.util.TextFold.fold(reply.trim()).trimEnd('.', '!')
        if (text.isEmpty() || text.length > 120 || text.any { !it.isLetter() && it !in " ,-" }) return null
        val words = text.split(Regex("[ ,]+")).dropWhile { it in setOf("да", "нет", "спасибо", "пожалуй") }
        val core = words.filterNot { it in setOf("это", "ты", "уже", "все", "мне", "теперь", "тут", "больше", "было") }
        return when {
            "ты" in words && "уже" in words && core.singleOrNull() in
                setOf("сделал", "выполнил", "прислал", "проверил", "ответил", "нашел", "рассказал") -> Resolution.CONFIRMED
            core.joinToString(" ") in setOf("не надо", "не нужно", "не требуется", "не актуально",
                "неактуально", "можешь забыть", "не нужно делать") -> Resolution.RELEASED
            else -> null
        }
    }

    fun question(promise: Promises.Promise): String =
        "Я говорил «${brief(promise.sentence)}». Не вижу подтверждения, что выполнил обещание. Это ещё актуально?"

    private fun brief(text: String) = text.trim().let {
        if (it.length <= 240) it else it.take(240).trimEnd { c -> c.isHighSurrogate() } + "…"
    }
}
