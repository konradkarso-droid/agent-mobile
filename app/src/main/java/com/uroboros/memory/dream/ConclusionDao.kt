package com.uroboros.memory.dream

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Таблица выводов ([ConclusionRow]) и итог шага выводов в строке ночи
 * ([DreamNight.conclusionsOutcome]). Пишет только шаг ночи
 * ([ConclusionStep]); показ ([ConclusionView]) и счёт разрядки любопытства
 * ([CuriosityGauge]) только читают.
 *
 * Итог ночи живёт здесь, а не в [DreamDao], чтобы у того и его подделок в
 * тестах ничего не менялось.
 *
 * Маппинг домен<->строка — здесь, в L0 (приём DreamDao.insertAll из #216 и
 * JudgeVerdictDao.put из #222): мозг конструирует доменный [Conclusion],
 * строку не знает; чтения тоже отдают домен, Room маппит SELECT * в POJO
 * без @Entity. Потребители зовут [insert] и читения как прежде — волна правок
 * у потребителей = 0.
 */
@Dao
interface ConclusionDao {

    /**
     * Вставка доменного вывода. Маппинг в строку [ConclusionRow] — здесь, в L0,
     * а не в мозге (CHECKLIST п.2/п.7): мозг не знает строки, потребители зовут
     * [insert] как прежде, поэтому волна правок у потребителей = 0. Конфликт
     * ключа — ошибка, а не пропуск (ABORT), как до правки.
     */
    suspend fun insert(conclusion: Conclusion): Long = insertRow(
        ConclusionRow(
            id = conclusion.id,
            nightAt = conclusion.nightAt,
            dreamNightAt = conclusion.dreamNightAt,
            dreamRecordIds = conclusion.dreamRecordIds,
            text = conclusion.text,
            accepted = conclusion.accepted,
            reason = conclusion.reason,
            askPrint = conclusion.askPrint,
            rechecked = conclusion.rechecked,
        )
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRow(row: ConclusionRow): Long

    /** Строки последних [nights] ночей с выводами: от новых ночей к старым, внутри ночи по порядку. */
    @Query(
        "SELECT * FROM conclusions WHERE nightAt IN " +
            "(SELECT DISTINCT nightAt FROM conclusions ORDER BY nightAt DESC LIMIT :nights) " +
            "ORDER BY nightAt DESC, id"
    )
    suspend fun lastNights(nights: Int): List<Conclusion>

    /** Ключи всех снов, по которым вывод пробовался, — принятый или отброшенный. */
    @Query("SELECT DISTINCT dreamNightAt, dreamRecordIds FROM conclusions")
    suspend fun triedKeys(): List<ConclusionKey>

    /**
     * Ключи снов, пробовавшихся с отпечатком [askPrint] ([ConclusionRow.askPrint]),
     * — их ответ при нынешней загрузке и нынешнем вопросе уже известен.
     */
    @Query("SELECT DISTINCT dreamNightAt, dreamRecordIds FROM conclusions WHERE askPrint = :askPrint")
    suspend fun triedKeysUnder(askPrint: String): List<ConclusionKey>

    /** Отброшенные выводы — для перепроверки кодом ([Conclusion.recheck]). */
    @Query("SELECT * FROM conclusions WHERE accepted = 0 ORDER BY id")
    suspend fun rejected(): List<Conclusion>

    /** Ключи снов с принятым выводом — они разряжены (см. [CuriosityPressure]). */
    @Query("SELECT DISTINCT dreamNightAt, dreamRecordIds FROM conclusions WHERE accepted = 1")
    suspend fun acceptedKeys(): List<ConclusionKey>

    @Query("SELECT COUNT(*) FROM conclusions WHERE accepted = 1")
    suspend fun countAccepted(): Int

    /**
     * Последний принятый вывод ночи [nightAt] — для описания ночи на вопрос о
     * снах (см. [DreamTopic.line]); null — принятых в ту ночь нет.
     */
    @Query("SELECT text FROM conclusions WHERE accepted = 1 AND nightAt = :nightAt ORDER BY id DESC LIMIT 1")
    suspend fun lastAcceptedText(nightAt: Long): String?

    /** Принятые выводы — для облака агента (memory.nav.Clouds). */
    @Query("SELECT * FROM conclusions WHERE accepted = 1")
    suspend fun accepted(): List<Conclusion>

    /**
     * Дописать итог шага выводов в ночь [nightAt]. Ноль тронутых строк —
     * строки этой ночи нет (сон сорвался), итог остался только в отчёте.
     */
    @Query("UPDATE nights SET conclusionsOutcome = :outcome WHERE nightAt = :nightAt")
    suspend fun setOutcome(nightAt: Long, outcome: String): Int

    /** Итог шага выводов последней ночи, где он был; null — ни разу. */
    @Query(
        "SELECT conclusionsOutcome FROM nights WHERE conclusionsOutcome IS NOT NULL " +
            "ORDER BY nightAt DESC LIMIT 1"
    )
    suspend fun lastOutcome(): String?
}
