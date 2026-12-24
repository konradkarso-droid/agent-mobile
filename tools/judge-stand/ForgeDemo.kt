package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.judge.lab.ForgeReview.Check
import com.uroboros.memory.judge.lab.ForgeReview.Proof

/** Обе тревоги остаются видимы. Уведомление о потерянной ссылке одно. */
internal fun forgeDemo(court: CourtComparison, raw: String) = buildString {
    val (high, low) = CourtStudy.exampleLayer(raw)
    var calls = 0
    val llm = object : MemoryJudge.Llm {
        override suspend fun answer(system: String, request: String) = "1"
    }
    val session = KnowledgeForge(court, ForkMeter.MODEL, llm, { _, _, _, _ ->
        LayerRead.Read(if (calls++ in 2..3) low else high)
    })
    val key = StreamKey("автор", "диалог", "билеты")
    val reply = CourtStudy.row(1, "Я этого про билеты не говорил.")
    val a = CourtStudy.row(2, "Я говорил про билеты в театр.")
    val b = CourtStudy.row(3, "Я говорил про билеты в музей.")
    fun submit(row: com.uroboros.memory.Sticker) = immediate { session.submit(row, reply, key, CourtStudy.may) }
    val x = submit(a)
    val y = submit(b)
    check(x.first?.question == Check.LINK && y.first?.previousQuestion == true) { "Вопрос о ссылке. ${x.stage} ${x.first} ${y.stage} ${y.first}" }
    appendLine("Учебная серия. Цифры и состояния слоя заданы искусственно.")
    appendLine("Обычный суд · два спора, в обоих 1 / 1.")
    appendLine("Доска А · ${Check.LINK.question}")
    appendLine("Доска Б · у двух споров общий источник. Вопрос не повторяется.")
    val left = checkNotNull(x.inquiry)
    val right = checkNotNull(y.inquiry)
    left.locate(a.id)
    check(right.statementId == a.id)
    for ((i, inquiry) in listOf(left, right).withIndex()) {
        check(inquiry.next().question == Check.CLAIM)
        val before = inquiry.next(listOf(Proof(Check.CLAIM, i == 0, 10L + i)))
        check(before.result.stop == CourtBoards.Stop.NO_CONTROL)
        val after = inquiry.next(control = listOf(Proof(Check.CLAIM, i == 0, 20L + i)))
        check(after.result.stop == CourtBoards.Stop.FIT)
        appendLine("Пара ${i+1} · ${if (i == 0) "одно утверждение" else "разные утверждения"}. ${after.result.stop.text}.")
    }
    check(submit(a).repeated && session.texts == 4 && session.layers == 7 && session.saved == 1)
    appendLine("Исходные споры сохранены. Чтений слоя ${session.layers} с эталоном, генераций ${session.texts}.")
    appendLine("Уточнение, контроль и повтор пары не обращались к модели.")
}
