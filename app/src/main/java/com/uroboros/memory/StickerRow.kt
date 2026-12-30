package com.uroboros.memory

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Строка таблицы «записи» (L0). Схема 1:1 со старым @Entity на [Sticker]: та же
 * таблица "stickers", тот же первичный ключ [id] с autoGenerate, те же поля и
 * дефолты в том же порядке — поэтому колонки на диске не меняются и миграция не
 * нужна (ARCHITECTURE §0: память цела).
 *
 * Слой: L0 (объявлен в MAP audit.yml). Android-зависимость [@Entity/PrimaryKey]
 * вынесена сюда из мозга [Sticker] (L3), потому что мозг переносим на десктоп;
 * §0: память выше полезности. Мозг НЕ конструирует строку: маппинг делает
 * [StickerDao] (L0), как уже сделано для Dream/DreamRow и DreamNight/DreamNightRow.
 *
 * Не покрыто: reflection; динамические импорты. При переносе на десктоп этот
 * файл уедет в L0-модуль вместе с [StickerDao] (отдельный шаг).
 */
@Entity(tableName = "stickers")
data class StickerRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
    val lastAccessedAt: Long = System.currentTimeMillis(),
    val accessCount: Int = 0,
    val tag: String = "general",
    val layer: String = Layer.GREEN.name,
    val expiryTime: Long? = null,
    val importance: String = Importance.MEDIUM.name,
    val reviewPending: Boolean = false,
    val source: String = SourceKind.USER_STATED.name,
    val confidence: String = ConfidenceLevel.OBSERVED.name,
    val userMatchCount: Int = 0,
    val userMatchUnpromptedCount: Int = 0,
    val rejectedAt: Long? = null,
    val rejectedVia: String? = null,
    val agentRecallCount: Int = 0,
    val lastAgentRecallAt: Long? = null,
    val basedOnId: Long? = null,
    val contentFolded: String? = null,
    val speaker: String? = null,
    val place: String? = null,
    val chat: String? = null,
    val addressRing: String? = null,
    val replyTo: String? = null,
    val messageId: Long? = null,
    val confirmationMessageId: Long? = null,
    val speakerIsBot: Boolean? = null,
)
