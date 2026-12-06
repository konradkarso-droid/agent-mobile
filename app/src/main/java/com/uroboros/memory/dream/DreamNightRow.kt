package com.uroboros.memory.dream

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Строка таблицы «итоги ночей» (L0). Схема 1:1 со старым @Entity на [DreamNight]:
 * та же таблица "nights", тот же первичный ключ, те же поля и дефолты — поэтому
 * колонки на диске не меняются и миграция не нужна (ARCHITECTURE §0: память цела).
 *
 * Слой: L0 (объявлен в MAP audit.yml). Android-зависимость [@Entity/PrimaryKey]
 * вынесена сюда из мозга [DreamNight] (L3), потому что мозг переносим на десктоп;
 * §0: память выше полезности. Мозг НЕ конструирует строку: маппинг делает
 * [DreamDao] (L0), как уже сделано для Dream/DreamRow. Направление построено
 * впервые в задаче Dream, здесь повторяется.
 *
 * Не покрыто: reflection; динамические импорты. При переносе на десктоп этот
 * файл уедет в L0-модуль вместе с [DreamDao] (отдельный шаг).
 */
@Entity(tableName = "nights")
data class DreamNightRow(
    @PrimaryKey val nightAt: Long,
    val dreams: Int,
    val dreamers: Int,
    val dreamersCold: Int,
    val dreamersArchive: Int,
    val coldDreams: Int,
    val archiveDreams: Int,
    val skippedHidden: Int,
    val skippedQuestions: Int,
    val skippedAgentReports: Int,
    val ceilingHit: Boolean,
    val startedBy: String? = null,
    val riverTributaries: Int? = null,
    val riverDreams: Int? = null,
    val skippedRequests: Int? = null,
    val skippedSocial: Int? = null,
    val unpromptedLeaderId: Long? = null,
    val selfLineOutcome: String? = null,
    val mirrorOutcome: String? = null,
    val conclusionsOutcome: String? = null,
    val dreamTopics: String? = null,
)
