package com.uroboros.memory.dream

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Строка таблицы mirror (L0): так [MirrorVariant] лежит на диске. Колонки, их
 * типы и значения по умолчанию те же, что были у самого варианта, поэтому
 * схема на диске не меняется и миграция не нужна. Что значит каждое поле —
 * написано в [MirrorVariant].
 *
 * Зачем отдельный класс: аннотации Room тянут Android в мозг ([MirrorStep],
 * [MirrorChecker] — L3), а мозг должен переноситься без него. Мозг строку не
 * конструирует и не читает: домен в строку и обратно переводит [MirrorDao].
 *
 * Чего нет: теста на совпадение полей строки и домена. Их соответствие держится
 * на одинаковых именах — Room при сборке читает домен из колонок по именам.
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
