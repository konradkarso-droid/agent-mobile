package com.uroboros.memory.dream

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Строка таблицы «варианты зеркала» (L0). Схема 1:1 со старым @Entity на
 * [MirrorVariant]: та же таблица "mirror", тот же первичный ключ с автогенерацией,
 * те же поля и дефолты — поэтому колонки на диске не меняются и миграция не
 * нужна (ARCHITECTURE §0: память цела).
 *
 * Слой: L0 (объявлен в MAP audit.yml). Android-зависимость [@Entity/@PrimaryKey]
 * вынесена сюда из мозга [MirrorVariant] (L3), потому что мозг переносим на
 * десктоп; §0: память выше полезности. Мозг НЕ конструирует строку: маппинг
 * делает [MirrorDao] (L0), как уже сделано для Dream/DreamRow и
 * DreamNight/DreamNightRow. Направление построено впервые в задаче Dream, здесь
 * повторяется.
 *
 * Отличие от Dream/DreamNight: id автогенерируется (@PrimaryKey(autoGenerate=true)),
 * поэтому insert возвращает long — новый id строки. Доменный [MirrorVariant]
 * получает этот id обратно через маппинг в [MirrorDao.insert], иначе запись
 * потеряет идентификатор сразу после сохранения.
 *
 * Не пок��ыто: reflection; динамические импорты. При переносе на десктоп этот
 * файл уедет в L0-модуль вместе с [MirrorDao] (отдельный шаг).
 */
@Entity(tableName = "mirror")
data class MirrorVariantRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val nightAt: Long,
    val kind: String,
    val text: String,
    val fromTurn: Int,
    val toTurn: Int,
    val excludedStems: String,
    val repliesSeen: Int = 0,
    val fulfilledAt: Long? = null,
    val fulfilledWords: String? = null,
    val fulfilledReply: String? = null,
)
