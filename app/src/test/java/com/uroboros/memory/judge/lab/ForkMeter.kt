package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.SentenceKind
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.Razvilka
import com.uroboros.memory.nav.RazvilkaDirection
import com.uroboros.memory.nav.RazvilkaHolder

/** Отдельный прибор разговора об агенте. Пример для классификации —
 * одна реплика после слов Александра о себе. Состояние из запроса
 * ночного судьи сюда не подходит. Показания никогда не идут в CourtBoards. */
internal class ForkMeter(private val direction: RazvilkaDirection) {
    companion object {
        const val MODEL = "c5918166cf0411c654822cfa68555f1c9e08161d8db972d9008e33fe2868fd81"
    }
    data class Snapshot(
        val model: String, val layer: Int, val agentSaid: String, val reply: String,
        val referenceDispute: FloatArray, val referenceFork: FloatArray, val actual: FloatArray,
    )

    data class Reading(val message: String, val share: Double? = null)

    fun describe(s: Snapshot?) = read(s).message

    fun read(s: Snapshot?): Reading {
        if (s == null) return Reading("Развилка без показания. Нужен снимок разговора об Александре.")
        if (s.model != MODEL || s.layer != direction.layer) return Reading("Отказ. Другая модель или слой.")
        val segment = Razvilka.segment(s.reply) ?: return Reading("Отказ. Нет реплики.")
        if (!PersonForm.of(s.agentSaid).aboutSpeaker || !PersonForm.of(segment).aboutAddressee ||
            SentenceKind.of(segment).kind != SentenceKind.Kind.STATEMENT || '?' in segment)
            return Reading("Отказ. Нужен ответ об агенте на его слова о себе.")
        val p = listOf(s.referenceDispute, s.referenceFork, s.actual).map { x ->
            if (x.any { !it.isFinite() }) return Reading("Отказ. Недостоверное состояние.")
            direction.pDispute(x)?.takeIf { it.isFinite() && it in 0.0..1.0 }
                ?: return Reading("Отказ. Ошибка ширины или числа.")
        }
        Razvilka.etalonRefusal(p[0], p[1])?.let { return Reading("Отказ. $it") }
        val plan = Razvilka.plan(s.reply, RazvilkaHolder.Direction.Ready(direction),
            RazvilkaHolder.Etalon.Recognized(p[0], p[1]))
        return Reading(Razvilka.meterLine(plan, LayerRead.Read(s.actual)), p[2].takeIf { plan is Razvilka.Plan.Read })
    }
}
