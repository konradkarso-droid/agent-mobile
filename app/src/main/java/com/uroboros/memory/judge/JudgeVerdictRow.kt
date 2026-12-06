package com.uroboros.memory.judge

import androidx.room.Entity

/**
 * Строка таблицы «разобранные пары» (L0). Схема 1:1 со старым @Entity на
 * [JudgeVerdict]: та же таблица "judge_verdicts", тот же составной первичный
 * ключ из трёх колонок, те же поля и дефолты — поэтому колонки на диске не
 * меняются и миграция не нужна (ARCHITECTURE §0: память цела; таблица уже
 * создана MIGRATION_8_9 и дополнена MIGRATION_9_10).
 *
 * Слой: L0. Android-зависимость [@Entity] вынесена сюда из мозга [JudgeVerdict]
 * (L3), потому что мозг переносим на десктоп; §0: память выше полезности. Мозг
 * НЕ конструирует строку: маппинг делает [JudgeVerdictDao] (L0), как уже сделано
 * для Dream/DreamRow, DreamNight/DreamNightRow и MirrorVariant/MirrorVariantRow.
 * Направление построено впервые в задаче Dream, здесь повторяется.
 *
 * Отличие от MirrorVariant: первичный ключ составной (firstId+secondId+
 * loadFingerprint), автогенерации нет, insert не возвращает id — приём как у
 * Dream. Отличие от Dream/DreamNight: таблица создавалась двумя миграциями
 * (8→9 создала 8 колонок, 9→10 добавила humanVerdict и reviewedAt), схема 1:1
 * с итоговым состоянием обеих.
 *
 * Не покрыто: reflection; динамические импорты. При переносе на десктоп этот
 * файл уедет в L0-модуль вместе с [JudgeVerdictDao] (отдельный шаг).
 */
@Entity(
    tableName = "judge_verdicts",
    primaryKeys = ["firstId", "secondId", "loadFingerprint"],
)
data class JudgeVerdictRow(
    /** Номер записи с меньшим id — см. про неупорядоченность пары в [JudgeVerdict]. */
    val firstId: Long,
    /** Номер записи с большим id. */
    val secondId: Long,
    /** Чем судили: короткий отпечаток модели и текста промпта вместе. */
    val loadFingerprint: String,
    /** Ответ модели, когда первой показали [firstId]. Одна цифра. */
    val forward: String,
    /** Ответ модели, когда первой показали [secondId]. Одна цифра. */
    val backward: String,
    /** Имя значения MemoryJudge.Verdict. Спором считается только единица в обоих порядках. */
    val verdict: String,
    val judgedAt: Long,
    /** Сколько заняла пара целиком, оба вопроса. */
    val spentMs: Long,
    /** Имя значения [HumanVerdict]. Ровно это поле убирает пару из списка на экране. */
    val humanVerdict: String = HumanVerdict.UNREVIEWED.name,
    /** Когда посмотрели. Справочно: состояние задаёт [humanVerdict], а не эта отметка. */
    val reviewedAt: Long? = null,
)
