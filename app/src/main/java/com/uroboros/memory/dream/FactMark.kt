package com.uroboros.memory.dream

/**
 * Ночная отметка у предложения записи: факт это о собеседнике или реплика
 * момента. Что отмечается, зачем и чего отметка не умеет — у
 * nav.PersonFacts; ставит её [FactMarkStep].
 *
 * Запись памяти отметка не меняет: ни текст, ни слой, ни касания. Отвергнутая
 * или удалённая запись своих отметок не теряет, но и в портрет не идёт —
 * портрет её не берёт.
 *
 * Слой: домен мозга (L3, объявлен в MAP audit.yml), без Android-зависимостей —
 * мозг переносим на десктоп (ARCHITECTURE §0). Строка таблицы fact_marks —
 * [FactMarkRow] (L0, составной ключ recordId+sentence, миграция 31_32);
 * домен раньше не выделялся: строка играла его роль. Мозг конструирует только
 * домен, маппинг домен↔строка — в [FactMarkDao] (L0), приём
 * Dream/DreamNight/Sticker/Conclusion (#216, #223). Чтения отдают домен: Room
 * маппит SELECT * в POJO без @Entity.
 */
data class FactMark(
    val recordId: Long,
    val sentence: String,
    /** Имя nav.PersonFacts.Verdict. */
    val verdict: String,
    val markedAt: Long,
)
