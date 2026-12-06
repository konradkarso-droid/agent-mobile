package com.uroboros.memory.dream

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Строка таблицы «варианты зеркала» (L0). Схема 1:1 со старым @Entity на
 * [MirrorVariant]: та же таблица "mirror", тот же первичный ключ с
 * автогенерацией, те же поля и дефолты — поэтому колонки на диске не меняются
 * и миграция не нужна (ARCHITECTURE §0: память цела; таблица уже создана
 * MIGRATION_24_25).
 *
 * Слой: L0. Android-зависимость [@Entity/@PrimaryKey] вынесена сюда из мозга
 * [MirrorVariant] (L3), потому что мозг переносим на десктоп; §0: память выше
 * полезности. Мозг НЕ конструирует строку: маппинг делает [MirrorDao] (L0), как
 * уже сделано для Dream/DreamRow и DreamNight/DreamNightRow. Направление
 * построено впервые в задаче Dream, здесь повторяется.
 *
 * Отличие от Dream/DreamNight: id автогенерируется, поэтому insert возвращает
 * long — новый id строки. Доменный [MirrorVariant] получает этот id обратно
 * через маппинг в [MirrorDao], иначе запись потеряет идентификатор сразу после
 * сохранения.
 *
 * Не покрыто: reflection; динамические импорты. При переносе на десктоп этот
 * файл уедет в L0-модуль вместе с [MirrorDao] (отдельный шаг).
 */
@Entity(tableName = "mirror")
data class MirrorVariantRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Ночь, в которую зеркало смотрело; то же значение, что у [DreamNight.nightAt]. */
    val nightAt: Long,
    /** Имя значения [Mirror.Kind]. */
    val kind: String,
    /** Вариант, как его дала модель, без нумерации и кавычек по краям. */
    val text: String,
    /** Номера ходов ленты, на которые смотрело зеркало, с единицы. */
    val fromTurn: Int,
    val toTurn: Int,
    /**
     * Основы текста, на который смотрело зеркало, через запятую: они при сверке
     * не засчитываются (см. [Mirror.check]).
     */
    val excludedStems: String,
    /** Со сколькими репликами владельца вариант уже сверен. */
    val repliesSeen: Int = 0,
    /** Время реплики, в которой вариант сбылся, мс; null — не сбылся. */
    val fulfilledAt: Long? = null,
    /** Совпавшие основы через запятую; null — не сбылся. */
    val fulfilledWords: String? = null,
    /**
     * Сама сбывшаяся реплика — для показа «сбылось в реплике «…»»; null — не
     * сбылся.
     */
    val fulfilledReply: String? = null,
)
