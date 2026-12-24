package com.uroboros.memory.judge.lab

import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.DirectSieve
import com.uroboros.memory.judge.SieveDecision

/** На стенде работают оба режима штатного сита без кеша между парами. */
internal class ForgeSieve(
    parsed: DirectJudgeDirections.Parsed, private val model: String, read: LayerReader,
    shortcut: Boolean,
) {
    private val scratch = CourtComparison.Scratch()
    private val sieve = DirectSieve(parsed, scratch, model, shortcut, read)
    val calls get() = sieve.layerCalls
    val saved get() = sieve.skippedReads

    suspend fun decide(a: Sticker, b: Sticker): SieveDecision {
        if (model != CourtComparison.TRAINED && model != ForkMeter.MODEL)
            return SieveDecision.Off("неизвестные веса")
        scratch.row = null
        return sieve.decide(a, b)
    }
}
