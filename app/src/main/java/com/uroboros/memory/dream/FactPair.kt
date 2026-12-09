package com.uroboros.memory.dream

/**
 * Спрошенная пара фактов одного собеседника: отменяет ли новый старый. Что
 * спрашивается, зачем и что значит ответ — у nav.FactAging; ставит её
 * [FactAgingStep]. Хранится с любым ответом: спрошенная пара второй раз не
 * спрашивается.
 *
 * Запись памяти пара не меняет: «отменяет» убирает старую строку только из
 * портрета.
 *
 * Слой: домен мозга (L3, объявлен в MAP audit.yml), без Android-зависимостей.
 * Строка fact_pairs — [FactPairRow] (L0, составной ключ
 * oldRecordId+oldSentence+newRecordId+newSentence, миграция 32_33); раньше
 * строка играла роль домена. Мозг конструирует только этот домен; маппинг
 * домен↔строка и Room-чтение живут в [FactPairDao] (L0). SELECT * маппится
 * Room в POJO без @Entity.
 */
data class FactPair(
    val oldRecordId: Long,
    val oldSentence: String,
    val newRecordId: Long,
    val newSentence: String,
    /** Имя nav.FactAging.Verdict. */
    val verdict: String,
    val askedAt: Long,
)
