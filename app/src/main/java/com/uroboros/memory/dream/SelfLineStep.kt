package com.uroboros.memory.dream

import com.uroboros.llm.MemoryModel
import com.uroboros.memory.MemoryDaos
import com.uroboros.memory.SaveResult
import com.uroboros.memory.judge.EngineJudgeLlm
import com.uroboros.memory.judge.JudgeGenerationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Шаг ночи «строка о себе»: прочитать, что известно, решить
 * ([SelfLine.decide]), спросить модель о теме, проверить и, если это
 * предложение, сохранить строку на проверку. Правило целиком — в [SelfLine];
 * здесь база, модель и порядок.
 *
 * Зовут ночь по кнопке (AgentService.startNight), после судьи, и заход шагов
 * ночи без кнопки — первым (когда и почему — [NightSteps]). Самостоятельный
 * судья строку не предлагает.
 *
 * Сохранение идёт только после проверки темы. Отмена (уступил разговору,
 * остановили) обрывает шаг раньше и ничего не оставляет.
 */
object SelfLineStep {
    // Только последняя проверенная тема в оперативной памяти. Сам текст
    // записи не копируется. Решение о предложении строки принимается заново.
    internal class Probe {
        private data class Item(val id: Long, val model: String, val stamp: List<Byte>, val topic: String)
        @Volatile private var last: Item? = null

        private fun stamp(text: String) = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.encodeToByteArray()).toList()

        fun clear() { last = null }

        fun verified(id: Long, text: String, model: String?): String? {
            val item = last ?: return null
            return item.topic.takeIf { item.id == id && item.model == model && item.stamp == stamp(text) &&
                SelfLine.checkTopic(it, id, text) == null }
        }

        fun remember(id: Long, text: String, before: String?, after: String?, topic: String) {
            last = if (!before.isNullOrBlank() && before == after && SelfLine.checkTopic(topic, id, text) == null)
                Item(id, before, stamp(text), topic) else null
        }
    }

    private val probe = Probe()


    /**
     * Системная инструкция вопроса о теме. Своя, не судьи: промпт и отпечаток
     * судьи не меняются.
     */
    const val SYSTEM =
        "Тебе дают запись из памяти. Назови её тему двумя–пятью словами, в предложном падеже, " +
            "как будто после слова «о». Бери слова из самой записи. Без слова «о», без точки, " +
            "без пояснений."

    /**
     * Потолок выдачи для темы. Объявленное число, не подобранное: несколько
     * слов с запасом на пробел и лишнее начало.
     */
    const val ANSWER_TOKENS = 24

    /**
     * Пройти шаг и вернуть одну строку итога для отчёта ночи и для
     * [DreamNight.selfLineOutcome]. Исключений не выпускает, кроме отмены.
     *
     * @param whyNot условия модели прямо перед вызовом (модель загружена, нет
     *   аварийного стопа, есть показания батареи, зона не критическая);
     *   null — можно звать.
     */
    suspend fun run(
        db: MemoryDaos,
        proposeLine: suspend (String, Long) -> SaveResult,
        engine: MemoryModel,
        whyNot: () -> String?,
    ): String = try {
        val stickers = db.stickerDao()
        val standing = UnpromptedLeader.standing(stickers.unpromptedTouches())
        val nights = db.dreamDao().lastUnpromptedLeaders(UnpromptedLeader.NIGHTS_WINDOW)
        val settled = standing.leaderId?.let { id ->
            val rows = stickers.settledIdentityBasedOn(id)
            when {
                rows.any { it.rejectedAt == null } -> SelfLine.Settled.ACCEPTED
                rows.isNotEmpty() -> SelfLine.Settled.REJECTED
                else -> null
            }
        }
        val decision = SelfLine.decide(
            SelfLine.Inputs(
                standing = standing,
                lastNights = nights,
                pendingId = stickers.pendingIdentity()?.id,
                acceptedCount = stickers.countAcceptedIdentity(),
                leaderSettled = settled,
            )
        )
        when (decision) {
            is SelfLine.Decision.Silent -> SelfLine.silentOutcome(decision.reason)
            is SelfLine.Decision.Probe -> attempt(decision.baseId, propose = false, db, proposeLine, engine, whyNot)
            is SelfLine.Decision.Propose -> attempt(decision.baseId, propose = true, db, proposeLine, engine, whyNot)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        "${SelfLine.OUTCOME_HEAD}не вышло — ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}"
    }

    /**
     * Спросить модель о теме [baseId], проверить и — при [propose] — сохранить.
     *
     * ВЫДАЧА ПОВТОРЯЕМАЯ ([MemoryModel.withDeterministicSampling]), попытка одна
     * за ночь, без повторов внутри ночи. Одна и та же запись каждую ночь даёт
     * одну и ту же тему, поэтому подобрать ответ под проверку повторами нельзя.
     * Цена: запись, чей пересказ не прошёл проверку, строку не получит, пока
     * не сменится сама запись.
     */
    private suspend fun attempt(
        baseId: Long,
        propose: Boolean,
        db: MemoryDaos,
        proposeLine: suspend (String, Long) -> SaveResult,
        engine: MemoryModel,
        whyNot: () -> String?,
    ): String {
        fun failed(reason: String) =
            if (propose) SelfLine.droppedOutcome(reason) else SelfLine.probeOutcome(baseId, null, reason)

        whyNot()?.let { return SelfLine.notOfferedOutcome(it) }
        val base = db.stickerDao().getById(baseId)
        if (base == null || base.reviewPending || base.rejectedAt != null) {
            probe.clear()
            return SelfLine.silentOutcome("№$baseId недоступна")
        }
        if (com.uroboros.memory.RiskTrigger.significantStems(base.content).isEmpty()) {
            probe.clear()
            return failed("в №$baseId нет значимых слов для темы")
        }

        val model = engine.loadFingerprint
        val verified = probe.verified(baseId, base.content, model)
        val topic = verified ?: run {
            probe.clear()
            val answer = try {
                engine.withDeterministicSampling {
                    EngineJudgeLlm(engine, ANSWER_TOKENS).answer(SYSTEM, base.content)
                }
            } catch (broken: JudgeGenerationException) {
                return failed("модель не ответила: ${broken.message ?: "без пояснения"}")
            }

            val topic = when (val parsed = SelfLine.parseTopic(answer)) {
                is SelfLine.Parsed.Refused -> return failed(parsed.reason)
                is SelfLine.Parsed.Topic -> parsed.text
            }
            SelfLine.checkTopic(topic, baseId, base.content)?.let { return failed(it) }
            currentCoroutineContext().ensureActive()
            if (!propose) probe.remember(baseId, base.content, model, engine.loadFingerprint, topic)
            topic
        }
        val note = if (verified == null) "" else " · тема повторно проверена без модели"
        if (!propose) return SelfLine.probeOutcome(baseId, topic, null) + note

        // Отмена, пришедшая за время ответа, не должна успеть оставить строку.
        currentCoroutineContext().ensureActive()
        return when (val saved = proposeLine(SelfLine.compose(topic), baseId)) {
            is SaveResult.Saved -> SelfLine.proposedOutcome(saved.id, baseId, topic, null)
            is SaveResult.SavedNearDuplicate ->
                SelfLine.proposedOutcome(saved.id, baseId, topic, saved.similarToContent)
            is SaveResult.Duplicate ->
                SelfLine.droppedOutcome("такая строка уже лежит — №${saved.existingId}")
        } + note
    }
}
