package com.uroboros.memory.dream

import com.uroboros.llm.ConversationHistory
import com.uroboros.llm.ModelGateway
import com.uroboros.memory.judge.EngineJudgeLlm
import com.uroboros.memory.judge.JudgeGenerationException
import com.uroboros.safety.HomeEvents.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Шаг ночи «зеркало»: собрать запрос из конца ленты, спросить модель,
 * разобрать ответ в варианты и сохранить их в таблицу зеркала. Правило целиком
 * — в [Mirror]; здесь база, модель и порядок.
 *
 * Зовут ночь по кнопке (AgentService.startNight) и заход шагов ночи без
 * кнопки ([NightSteps]) — оба после строки о себе. Самостоятельный судья
 * зеркала не зовёт.
 *
 * ВЫДАЧА СЛУЧАЙНАЯ — решение владельца. Вызов НЕ обёрнут в
 * [com.uroboros.llm.MemoryModel.withDeterministicSampling]: зеркало сочиняет, и три варианта на
 * повторяемой выдаче были бы одним и тем же ответом каждую ночь. Идёт на
 * разговорных настройках, которые движку вернул шаг перед ним.
 *
 * Отмена (уступил разговору, остановили) обрывает шаг, и ничего не
 * сохраняется. Ответ, оборванный сторожем, — не ответ: вариантов нет.
 */
object MirrorStep {
    private val pending = MirrorPending()

    /**
     * Потолок выдачи. Объявленное число, не подобранное: три коротких варианта
     * с запасом.
     */
    const val ANSWER_TOKENS = 150

    /**
     * Пройти шаг и вернуть одну строку итога для отчёта ночи и для
     * [DreamNight.mirrorOutcome]. Исключений не выпускает, кроме отмены.
     *
     * @param talk последний разговор (ConversationHistory.lastTalk); null —
     *   открытая лента пуста, а архив не прочитался.
     * @param whyNot условия модели прямо перед вызовом; null — можно звать.
     */
    suspend fun run(
        dao: MirrorDao,
        engine: ModelGateway,
        nightAt: Long,
        talk: ConversationHistory.LastTalk?,
        automatic: Boolean,
        whyNot: () -> String?,
    ): String = run(pending, dao, engine, nightAt, talk, automatic, whyNot)

    internal suspend fun run(
        ledger: MirrorPending,
        dao: MirrorDao,
        engine: ModelGateway,
        nightAt: Long,
        talk: ConversationHistory.LastTalk?,
        automatic: Boolean,
        whyNot: () -> String?,
    ): String = try {
        attempt(ledger, dao, engine, nightAt, talk, automatic, whyNot)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        "${Mirror.OUTCOME_HEAD}не вышло — ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}"
    }

    private suspend fun attempt(
        pending: MirrorPending,
        dao: MirrorDao,
        engine: ModelGateway,
        nightAt: Long,
        talk: ConversationHistory.LastTalk?,
        automatic: Boolean,
        whyNot: () -> String?,
    ): String {
        if (talk == null) return Mirror.silentOutcome("лента пуста, архив ленты не прочитался")
        val request = when (val built = Mirror.request(talk.turns, talk.archiveIndex)) {
            is Mirror.Request.Silent -> return Mirror.silentOutcome(built.reason)
            is Mirror.Request.Ready -> built
        }
        whyNot()?.let { return Mirror.silentOutcome(it) }

        val key = pending.key(request, talk.turns.lastOrNull()?.at)
        if (pending.waiting(key, nightAt, automatic) { dao.awaitingFirstReply(it) }) {
            return Mirror.silentOutcome("разговор прежний, прошлый прогноз ждёт первой реплики")
        }

        fun failed(reason: String) =
            Mirror.lookedOutcome(request.fromTurn, request.toTurn, 0, reason, request.archiveIndex)

        currentCoroutineContext().ensureActive()
        whyNot()?.let { return Mirror.silentOutcome(it) }
        val answer = try {
            EngineJudgeLlm(engine, ANSWER_TOKENS, Work.MIRROR).answer(Mirror.SYSTEM, request.text)
        } catch (broken: JudgeGenerationException) {
            return failed("модель не ответила: ${broken.message ?: "без пояснения"}")
        }

        val parsed = Mirror.parse(answer)
        if (parsed.isEmpty()) {
            return Mirror.lookedOutcome(request.fromTurn, request.toTurn, 0, archiveIndex = request.archiveIndex)
        }
        val owned = Mirror.ownerVariants(parsed)
        val variants = owned.variants
        fun looked() = Mirror.lookedOutcome(
            request.fromTurn, request.toTurn, variants.size, archiveIndex = request.archiveIndex, owned = owned,
        )
        if (variants.isEmpty()) return looked()

        // Отмена, пришедшая за время ответа, не должна успеть оставить варианты.
        currentCoroutineContext().ensureActive()
        val excluded = Mirror.joinStems(request.excludedStems)
        dao.insertAll(
            variants.map {
                MirrorVariant(
                    nightAt = nightAt,
                    kind = Mirror.Kind.NEXT.name,
                    text = it,
                    fromTurn = request.fromTurn,
                    toTurn = request.toTurn,
                    excludedStems = excluded,
                )
            }
        )
        pending.recorded(key, nightAt, variants.any {
            Mirror.check(it, request.excludedStems, 0, it)?.fulfilledWords != null
        })
        return looked()
    }
}
