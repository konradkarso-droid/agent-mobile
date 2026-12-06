package com.uroboros.memory.dream

import androidx.room.Entity

/**
 * Строка таблицы «сны» (L0). Схема 1:1 со старым @Entity на [Dream]: та же
 * таблица "dreams", те же первичные ключи, те же 12 полей и дефолты — поэтому
 * колонки на диске не меняются и миграция не нужна (ARCHITECTURE §0: память цела).
 *
 * Слой: L0 (объявлен в MAP audit.yml). Android-зависимость [@Entity/Room]
 * вынесена сюда из мозга [Dream] (L3), потому что мозг переносим на десктоп;
 * §0: память выше полезности. Мозг НЕ конструирует строку: маппинг делает
 * [DreamDao] (L0), см. PR2. Направление строим впервые — эталона в проекте нет
 * ([ConclusionRow] проверен: там мозг конструирует строку сам, границу нарушает).
 *
 * Временное состояние (PR1): класс помечен @Entity, но ещё НЕ в entities[] базы —
 * Room его игнорирует, таблица не дублируется, сборка зелёная. Активируется в PR2.
 * Не покрыто: reflection; динамические импорты.
 */
@Entity(
    tableName = "dreams",
    primaryKeys = ["nightAt", "recordIds"],
)
data class DreamRow(
    val nightAt: Long,
    val recordIds: String,
    val kind: String,
    val servedCount: Int = 0,
    val lastServedAt: Long? = null,
    val recalledCount: Int = 0,
    val lastRecalledAt: Long? = null,
    val pickedUpCount: Int = 0,
    val lastPickedUpAt: Long? = null,
    val askedAt: Long? = null,
    val answeredCount: Int = 0,
    val lastAnsweredAt: Long? = null,
)
