package com.uroboros.memory.dream

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface DreamDao {

    /**
     * Сны одной ночи. Повтор ключа молча пропускается: одна цепочка в одну ночь
     * снится один раз (см. [Dream]).
     *
     * Принимает доменный [Dream], вставляет [DreamRow]: маппинг здесь, в L0, а
     * не в мозге (CHECKLIST п.2/п.7). Потребитель в L3 зовёт [insertAll] и не
     * знает [DreamRow] — поэтому волна потребителей этой правки = 0.
     */
    suspend fun insertAll(dreams: List<Dream>) = insertRows(dreams.map {
        DreamRow(it.nightAt, it.recordIds, it.kind, it.servedCount, it.lastServedAt,
                 it.recalledCount, it.lastRecalledAt, it.pickedUpCount, it.lastPickedUpAt,
                 it.askedAt, it.answeredCount, it.lastAnsweredAt)
    })

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRows(rows: List<DreamRow>)

    /**
     * Итог ночи. Повтор ключа — ошибка, а не пропуск: два прохода с одним
     * началом слили бы сны двух ночей в одну.
     *
     * Принимает доменный [DreamNight], вставляет [DreamNightRow]: маппинг здесь,
     * в L0, а не в мозге (CHECKLIST п.2/п.7). Потребитель в L3 зовёт [insertNight]
     * и не знает [DreamNightRow] — поэтому волна потребителей этой правки = 0.
     */
    suspend fun insertNight(night: DreamNight) = insertNightRow(DreamNightRow(
        night.nightAt, night.dreams, night.dreamers, night.dreamersCold,
        night.dreamersArchive, night.coldDreams, night.archiveDreams,
        night.skippedHidden, night.skippedQuestions, night.skippedAgentReports,
        night.ceilingHit, night.startedBy, night.riverTributaries, night.riverDreams,
        night.skippedRequests, night.skippedSocial, night.unpromptedLeaderId,
        night.selfLineOutcome, night.mirrorOutcome, night.conclusionsOutcome,
        night.dreamTopics,
    ))

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNightRow(row: DreamNightRow)

    /**
     * Последняя ночь — или null, если прохода не было ни разу. Берётся по
     * итогам, а не по снам: ночь без снов тоже ночь (см. [DreamNight]).
     */
    @Query("SELECT * FROM nights ORDER BY nightAt DESC LIMIT 1")
    suspend fun lastNight(): DreamNight?

    @Query("SELECT * FROM dreams WHERE nightAt = :nightAt")
    suspend fun ofNight(nightAt: Long): List<Dream>

    /**
     * Сны [count] ночей подряд, от новых к старым, пропустив [skip] последних.
     * Ночи берутся по итогам, а не по снам: ночь без снов тоже ночь и тоже
     * занимает место в счёте (см. [DreamNight]). Кому какой [skip] — у
     * вызывающих: проходу нужны ночи перед новой ([DreamRunner.run]),
     * давлению — ночи перед последней ([SleepPressure.measure]).
     */
    @Query(
        "SELECT * FROM dreams WHERE nightAt IN " +
            "(SELECT nightAt FROM nights ORDER BY nightAt DESC LIMIT :count OFFSET :skip)"
    )
    suspend fun ofRecentNights(count: Int, skip: Int): List<Dream>

    /**
     * Сны не старше [since], которые хоть раз подхвачены, вспомнены или
     * получили ответ, — только они и могут сжать пружину любопытства (см.
     * [CuriosityPressure]). Остальные дали бы ноль, и читать их незачем.
     */
    @Query(
        "SELECT * FROM dreams WHERE nightAt >= :since " +
            "AND (pickedUpCount > 0 OR recalledCount > 0 OR answeredCount > 0)"
    )
    suspend fun stirredSince(since: Long): List<Dream>

    /**
     * Все сны любой ночи с наборами записей [recordIds] — для несказанных
     * выводов, к которым окно не применяется (см. CuriosityPressure,
     * «НЕСКАЗАННОЕ НЕ ОСТЫВАЕТ»). Наборов — сколько принятых выводов.
     */
    @Query("SELECT * FROM dreams WHERE recordIds IN (:recordIds)")
    suspend fun withRecords(recordIds: List<String>): List<Dream>

    /** Сколько ночей прошло строго после [after] (см. CuriosityPressure.Teller.nights). */
    @Query("SELECT COUNT(*) FROM nights WHERE nightAt > :after")
    suspend fun nightsAfter(after: Long): Int

    /**
     * Когда владельцу в последний раз предложено спросить о сне; null — ни
     * разу. Нужно, чтобы знать, ждёт ли вопрос ответа (см. [CuriosityAsk]).
     */
    @Query("SELECT MAX(askedAt) FROM dreams")
    suspend fun lastAskedAt(): Long?

    /**
     * Лидеры по касаниям без подсказки последних [limit] ночей, от новых к
     * старым ([DreamNight.unpromptedLeaderId]; null — лидера не было или его
     * тогда не записывали). Ряд для условия кандидата, см. [UnpromptedLeader].
     */
    @Query("SELECT unpromptedLeaderId FROM nights ORDER BY nightAt DESC LIMIT :limit")
    suspend fun lastUnpromptedLeaders(limit: Int): List<Long?>

    /**
     * Дописать итог шага «строка о себе» в ночь [nightAt] (см.
     * [DreamNight.selfLineOutcome]). Возвращает число тронутых строк: ноль —
     * строки этой ночи нет (сон сорвался), и итог остался только в отчёте.
     */
    @Query("UPDATE nights SET selfLineOutcome = :outcome WHERE nightAt = :nightAt")
    suspend fun setSelfLineOutcome(nightAt: Long, outcome: String): Int

    /** Итог шага «строка о себе» последней ночи, где шаг был; null — ни разу. */
    @Query(
        "SELECT selfLineOutcome FROM nights WHERE selfLineOutcome IS NOT NULL " +
            "ORDER BY nightAt DESC LIMIT 1"
    )
    suspend fun lastSelfLineOutcome(): String?

    /**
     * Дописать итог зеркала в ночь [nightAt] (см. [DreamNight.mirrorOutcome]).
     * Ноль тронутых строк — как у [setSelfLineOutcome].
     */
    @Query("UPDATE nights SET mirrorOutcome = :outcome WHERE nightAt = :nightAt")
    suspend fun setMirrorOutcome(nightAt: Long, outcome: String): Int

    /** Итог зеркала последней ночи, где оно было; null — ни разу. */
    @Query(
        "SELECT mirrorOutcome FROM nights WHERE mirrorOutcome IS NOT NULL " +
            "ORDER BY nightAt DESC LIMIT 1"
    )
    suspend fun lastMirrorOutcome(): String?

    /**
     * Дописать темы снов в ночь [nightAt] (см. [DreamNight.dreamTopics]).
     * Ноль тронутых строк — как у [setSelfLineOutcome].
     */
    @Query("UPDATE nights SET dreamTopics = :topics WHERE nightAt = :nightAt")
    suspend fun setDreamTopics(nightAt: Long, topics: String): Int

    /** Ночи с принятыми темами снов — для облака агента (memory.nav.Clouds). */
    @Query("SELECT * FROM nights WHERE dreamTopics IS NOT NULL AND dreamTopics != ''")
    suspend fun nightsWithTopics(): List<DreamNight>
}
