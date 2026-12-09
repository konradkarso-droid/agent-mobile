package com.uroboros.memory.dream

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Строка таблицы «ночные отметки» fact_marks (L0). Схема 1:1 с прежним
 * состоянием: та же таблица, тот же составной ключ recordId+sentence
 * (миграция 31_32), те же поля — колонки на диске не меняются и миграция не
 * нужна (ARCHITECTURE §0: память цела).
 *
 * Слой: L0 (объявлен в MAP audit.yml). Android-зависимость [@Entity/Room]
 * живёт здесь, а не в домене [FactMark] (L3) и не в мозге [FactMarkStep] (L3),
 * потому что мозг переносим на десктоп; §0: память выше полезности. Мозг НЕ
 * конструирует строку: маппинг делает [FactMarkDao] (L0), приём
 * Dream/DreamNight/Sticker/Conclusion (#216, #223). При переносе на десктоп
 * этот файл уедет в L0-модуль вместе с dao.
 *
 * Смысл отметки — что отмечается, зачем и чего она не умеет — в домене
 * [FactMark] и у nav.PersonFacts.
 */
@Entity(tableName = "fact_marks", primaryKeys = ["recordId", "sentence"])
data class FactMarkRow(
    val recordId: Long,
    val sentence: String,
    /** Имя nav.PersonFacts.Verdict. */
    val verdict: String,
    val markedAt: Long,
)

@Dao
interface FactMarkDao {

    /**
     * Вставка доменной отметки. Маппинг в строку [FactMarkRow] — здесь, в L0,
     * а не в мозге (канал C, пункт 2): мозг не знает строки, потребитель зовёт
     * [put] как прежде, поэтому волна правок у потребителей = 0. Повтор ключа —
     * замена прежней отметки, как до правки.
     */
    suspend fun put(mark: FactMark) = insertRow(
        FactMarkRow(mark.recordId, mark.sentence, mark.verdict, mark.markedAt)
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRow(row: FactMarkRow)

    /**
     * Все отметки — доменом: Room маппит SELECT * в POJO без @Entity (приём
     * #216). Читают шаг разметки ([FactMarkStep]) и портрет ([FactsReader]).
     */
    @Query("SELECT * FROM fact_marks")
    suspend fun all(): List<FactMark>
}
