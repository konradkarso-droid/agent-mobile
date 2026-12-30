package com.uroboros.memory.dream

import com.uroboros.llm.MemoryModel
import com.uroboros.memory.MemoryDaos
import com.uroboros.memory.judge.EngineJudgeLlm
import com.uroboros.memory.judge.JudgeGenerationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Шаг ночи «темы снов»: спрашивать модель тему снов ночи по порядку
 * [DreamTopic.newestFirst], пока не принято [DreamTopic.MAX_DREAMS] тем или не
 * спрошено [DreamTopic.MAX_ATTEMPTS] снов, и записать принятые в строку ночи
 * ([DreamNight.dreamTopics]). Правило целиком — в [DreamTopic]; здесь база,
 * модель и порядок.
 *
 * Зовут ночь по кнопке (AgentService.startNight) и заход шагов ночи без кнопки
 * ([NightSteps]) — оба после выводов.
 *
 * ВЫДАЧА ПОВТОРЯЕМАЯ ([MemoryModel.withDeterministicSampling]), как у выводов и
 * строки о себе: одна и та же ночь даёт одни и те же темы.
 *
 * Сон, где есть запись на проверке, отвергнутая или пропавшая, темы не
 * получает: тема ушла бы в разговор, а скрытое туда не идёт.
 *
 * СБОЙ — НЕ ПРОБА (как у [ConclusionStep]): модель не ответила или ответ оборвал
 * сторож — шаг кончается, принятое до сбоя сохраняется.
 *
 * Не пишет в записи памяти, не трогает касания, вспоминание и подхват.
 */
object DreamTopicStep {

    /**
     * Пройти шаг для ночи [nightAt]: записать темы в строку ночи и вернуть
     * строку итога для отчёта. Исключений не выпускает, кроме отмены.
     */
    suspend fun run(
        db: MemoryDaos,
        engine: MemoryModel,
        nightAt: Long,
        whyNot: () -> String?,
    ): String = try {
        attempt(db, engine, nightAt, whyNot)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        "${DreamTopic.OUTCOME_HEAD}не вышло — ${t.javaClass.simpleName}: ${t.message ?: "без пояснения"}"
    }

    private suspend fun attempt(
        db: MemoryDaos,
        engine: MemoryModel,
        nightAt: Long,
        whyNot: () -> String?,
    ): String {
        val stickers = db.stickerDao()
        val dreams = DreamTopic.newestFirst(db.dreamDao().ofNight(nightAt), { it.ids() }, { it.recordIds })
        if (dreams.isEmpty()) {
            db.dreamDao().setDreamTopics(nightAt, "")
            return DreamTopic.silentOutcome("снов этой ночи нет")
        }
        val usable = buildList {
            for (dream in dreams) {
                if (size >= DreamTopic.MAX_ATTEMPTS) break
                val records = dream.ids().map { stickers.getById(it) }
                if (records.any { it == null || it.reviewPending || it.rejectedAt != null }) continue
                add(records.map { it!!.content })
            }
        }
        if (usable.isEmpty()) {
            db.dreamDao().setDreamTopics(nightAt, "")
            return DreamTopic.silentOutcome("во всех снах есть скрытые записи")
        }

        val result = select(usable, engine, whyNot)
        // Отмена, пришедшая за время ответа, не должна успеть оставить темы.
        currentCoroutineContext().ensureActive()
        if (result.stoppedBy != null && !result.answered) {
            return DreamTopic.silentOutcome(result.stoppedBy)
        }
        db.dreamDao().setDreamTopics(nightAt, DreamTopic.store(result.accepted))
        return DreamTopic.doneOutcome(result.accepted, result.dropped, result.stoppedBy)
    }

    internal data class Result(val accepted: List<String>, val dropped: List<String>, val stoppedBy: String?,
                               val answered: Boolean)

    internal suspend fun select(usable: List<List<String>>, engine: MemoryModel, whyNot: () -> String?): Result {
        // Только внутри этого прохода. Модель видит ровно эти тексты в этом
        // порядке. Не объединяем похожие сны и не храним ответы между ночами.
        val seen = mutableSetOf<Pair<String, List<String>>>()
        var answered = false
        val accepted = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        var stoppedBy: String? = null
        for (texts in usable.take(DreamTopic.MAX_ATTEMPTS)) {
            currentCoroutineContext().ensureActive()
            if (accepted.size >= DreamTopic.MAX_DREAMS) break
            val why = whyNot()
            if (why != null) {
                stoppedBy = why
                break
            }
            val model = engine.loadFingerprint?.takeIf { it.isNotBlank() }
            if (model != null && (model to texts) in seen) {
                dropped += "те же записи уже проверены этой моделью"
                continue
            }
            if (!DreamTopic.canName(texts)) {
                dropped += "в записях нет значимых слов для темы"
                continue
            }
            val answer = try {
                engine.withDeterministicSampling {
                    EngineJudgeLlm(engine, DreamTopic.ANSWER_TOKENS).answer(DreamTopic.SYSTEM, DreamTopic.request(texts))
                }
            } catch (broken: JudgeGenerationException) {
                stoppedBy = "модель не ответила: ${broken.message ?: "без пояснения"}"
                break
            }
            answered = true
            if (model != null && model == engine.loadFingerprint) seen.add(model to texts)
            when (val parsed = DreamTopic.parse(answer)) {
                is DreamTopic.Parsed.Refused -> dropped += parsed.reason
                is DreamTopic.Parsed.Topic -> {
                    val reason = DreamTopic.check(parsed.text, texts)
                    if (reason == null && parsed.text !in accepted) accepted += parsed.text
                    else if (reason != null) dropped += reason
                }
            }
        }
        return Result(accepted, dropped, stoppedBy, answered)
    }
}
