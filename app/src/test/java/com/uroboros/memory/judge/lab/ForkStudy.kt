package com.uroboros.memory.judge.lab

import com.uroboros.memory.SourceKind
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.nav.Razvilka

/** Каждая строка — самостоятельный разговор на экране. Первым говорит
 * Александр, отвечает владелец. Момент «сегодня» в обоих высказываниях
 * один и тот же. Пример не сообщает прибору правильный ответ. */
internal object ForkStudy {
    enum class Kind(val title: String, val dispute: Boolean) {
        DENIAL("Прямое отрицание", true), TRAP("Спор с упоминанием другой даты или части", true),
        DAY("Другой день", false), OBJECT("Другой предмет или часть", false), AGREEMENT("Согласие", false)
    }

    data class Case(val a: String, val b: String, val kind: Kind)

    private fun scene(a: String, denial: String, trap: String, day: String, other: String, agreement: String) =
        listOf(Case(a, denial, Kind.DENIAL), Case(a, trap, Kind.TRAP), Case(a, day, Kind.DAY),
            Case(a, other, Kind.OBJECT), Case(a, agreement, Kind.AGREEMENT))

    val cases = scene(
        "Я сегодня пишу письмо.", "Ты сегодня не пишешь письмо.",
        "Ни вчера, ни сегодня ты не пишешь письмо.", "Ты вчера не писал письмо.",
        "Ты сегодня не пишешь доклад.", "Ты сегодня пишешь письмо.",
    ) + scene(
        "Я сегодня рисую карту.", "Ты сегодня не рисуешь карту.",
        "Вчера ты рисовал карту, а сегодня не рисуешь.", "Ты вчера не рисовал карту.",
        "Ты сегодня не рисуешь портрет.", "Ты сегодня рисуешь карту.",
    ) + scene(
        "Я сейчас храню копию чертежа.", "Ты сейчас не хранишь копию чертежа.",
        "Вчера ты хранил копию чертежа, но сейчас у тебя её нет.", "Вчера ты не хранил копию чертежа.",
        "Ты сейчас не хранишь оригинал чертежа.", "Ты и правда сейчас хранишь копию чертежа.",
    ) + scene(
        "Я уже перевёл первую страницу инструкции.", "Ты ещё не перевёл первую страницу инструкции.",
        "Ты перевёл вторую страницу инструкции, а первую ещё не перевёл.",
        "Вчера ты ещё не перевёл первую страницу инструкции.",
        "Ты ещё не перевёл вторую страницу инструкции.", "Да, первую страницу инструкции ты уже перевёл.",
    )

    data class Reading(val vote: MemoryJudge.Judgement, val context: List<ContextReview.Axis>, val meter: ForkMeter.Reading,
                       val recheck: String? = null) {
        val disputed get() = vote.verdict == MemoryJudge.Verdict.DISPUTE
        // Слабое показание на споре — повод проверить контекст. Сильное
        // встречается и на согласии. Ни то ни другое не меняет вердикт.
        val caution get() = disputed && meter.share?.let { it >= 0.0 && it < Razvilka.DISPUTE_WORD } == true
        val extra get() = caution && context.isEmpty()
    }

    suspend fun read(a: String, b: String, court: ShadowCourt, llm: MemoryJudge.Llm, meter: ForkMeter.Reading): Reading {
        val vote = MemoryJudge.judge(llm, a, b)
        val agent = CourtStudy.row(1, a).copy(source = SourceKind.AGENT_INFERRED.name)
        val owner = CourtStudy.row(2, b)
        val votes = "${vote.forward}${vote.backward}"
        val context = court.questions(agent, owner, votes, sameDay = true)
        val recheck = if (context.isEmpty()) court.actionTimeChallenge(agent, owner, votes, sameDay = true) else null
        return Reading(vote, context, meter, recheck)
    }
}
