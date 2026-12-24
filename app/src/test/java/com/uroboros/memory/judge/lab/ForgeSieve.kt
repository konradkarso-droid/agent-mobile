package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.DirectSieve
import com.uroboros.memory.judge.SieveDecision

/** Один последовательный сеанс. Эталон и первую пару целиком проводит
 * штатное сито. Короткий путь может только передать пару печатному судье.
 * Второй доли в этом случае нет, записывать строку сита нельзя. */
internal class ForgeSieve(
    parsed: DirectJudgeDirections.Parsed, private val model: String, private val read: LayerReader,
    private val shortcut: Boolean,
) {
    private val direction = (parsed as? DirectJudgeDirections.Parsed.Ok)?.directions
    private val scratch = CourtComparison.Scratch()
    private var ready = false
    private var firstReading: LayerRead? = null
    var calls = 0
        private set
    var saved = 0
        private set

    private suspend fun measure(wall: String, head: String, tail: String, layer: Int): LayerRead {
        calls++
        return read(wall, head, tail, layer)
    }

    private val full = DirectSieve(parsed, scratch, model) { wall, head, tail, layer ->
        firstReading?.also { firstReading = null } ?: measure(wall, head, tail, layer)
    }

    suspend fun decide(a: Sticker, b: Sticker): SieveDecision {
        if (model != CourtComparison.TRAINED && model != ForkMeter.MODEL)
            return SieveDecision.Off("неизвестные веса")
        scratch.row = null
        if (ready && shortcut && direction != null) {
            val r = measure(DirectJudge.WALL, DirectJudge.head(a.content), DirectJudge.tail(b.content), direction.layer)
            val share = (r as? LayerRead.Read)?.let { direction.pDispute(it.mean) }
            if (share != null && share >= DirectJudge.SIEVE_THRESHOLD) {
                saved++
                return SieveDecision.Keep
            }
            // Малое число, ошибка или остановка. Первое показание передаём
            // без повторного вызова. Решение и отключение остаются у DirectSieve.
            firstReading = r
        }
        return try {
            full.decide(a, b).also { ready = it is SieveDecision.Keep || it is SieveDecision.Drop }
        } finally {
            firstReading = null
        }
    }
}
