package com.uroboros.memory.dream

import android.content.Context
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.Sticker
import com.uroboros.memory.StickerDao

/**
 * Раздел «Выводы» в «Показать» и строка прибора в «Подробно».
 *
 * ТОЛЬКО ЧТЕНИЕ, НИ ОДНОЙ КНОПКИ — как у зеркала ([MirrorView]): вывод
 * никуда не подаётся, соглашаться с ним нечем. Всё читается из базы при
 * показе, поэтому переживает перезапуск.
 *
 * Сон под выводом показывается живыми записями, по номеру и без отметки
 * обращения. Если звено сна теперь молчит ([Dream.silences]), молчит и вывод:
 * он сложен из слов этих записей и выдал бы их. Правило одно с показом снов.
 *
 * ЧЕГО НЕ УМЕЕТ: показывает только последние [NIGHTS] ночей с выводами;
 * прежние лежат в базе, и в приборе («всего сделано») они считаются.
 */
class ConclusionView(
    private val conclusions: ConclusionDao,
    private val dreams: DreamDao,
    private val stickers: StickerDao,
) {

    constructor(context: Context) : this(
        MemoryDatabase.getInstance(context).conclusionDao(),
        MemoryDatabase.getInstance(context).dreamDao(),
        MemoryDatabase.getInstance(context).stickerDao(),
    )

    suspend fun section(): String = render(conclusions.lastOutcome(), items(conclusions.lastNights(NIGHTS)))

    /** Выводы [given] с их снами и записями звеньев — для показа и для доски (memory.desk). */
    suspend fun items(given: List<Conclusion>): List<Item> {
        val nights = HashMap<Long, Map<String, Dream>>()
        return given.map { conclusion ->
            val ofNight = nights.getOrPut(conclusion.dreamNightAt) {
                dreams.ofNight(conclusion.dreamNightAt).associateBy { it.recordIds }
            }
            val dream = ofNight[conclusion.dreamRecordIds]
            Item(conclusion, dream, dream?.ids().orEmpty().map { stickers.getById(it) })
        }
    }

    suspend fun meter(): String = meter(conclusions.lastOutcome(), conclusions.countAccepted())

    /**
     * Вывод с тем, что нужно для показа сна.
     *
     * @property dream сон вывода; null — сна в таблице снов нет (тогда вывод
     *   молчит: проверить звенья нечем).
     * @property records записи звеньев по порядку; null — записи нет.
     */
    data class Item(val conclusion: Conclusion, val dream: Dream?, val records: List<Sticker?>) {
        /**
         * Вывод молчит: сна нет, записей нет или звено молчит. Правило одно —
         * для раздела и для доски.
         */
        val silent: Boolean get() = dream == null || records.isEmpty() || records.any { Dream.silences(it) }
    }

    companion object {

        /**
         * Сколько ночей показывать. Объявленное число, не подобранное: чтобы
         * раздел оставался читаемым.
         */
        const val NIGHTS = 7

        private const val NEVER =
            "ночей с выводами не было — они делаются ночью, когда агент уснул сам или по долгому нажатию «Разбор памяти»"

        const val SILENT = "вывод по сну молчит — звено на проверке или удалено"

        /** Пометка вывода, прошедшего перепроверку без модели ([Conclusion.rechecked]). */
        const val RECHECKED = "прежний ответ, прошёл перепроверку без модели"

        /**
         * Строка прибора. Итог последней ночи печатается всегда — в том числе
         * причина молчания, иначе «связывать нечего» не отличить от «сломано».
         */
        fun meter(lastOutcome: String?, accepted: Int): String =
            Conclusion.OUTCOME_HEAD + "последняя ночь — " +
                (lastOutcome?.removePrefix(Conclusion.OUTCOME_HEAD) ?: NEVER) +
                " · всего сделано $accepted"

        /** Слова раздела. [items] — от новых ночей к старым, внутри ночи по порядку. */
        fun render(lastOutcome: String?, items: List<Item>): String = buildString {
            append("ВЫВОДЫ\n")
            append("Последняя ночь: ").append(lastOutcome?.removePrefix(Conclusion.OUTCOME_HEAD) ?: NEVER)
            append("\nМысли агента о связи записей сна. Пока никуда не подаются — только здесь.")
            var night: Long? = null
            for (item in items) {
                val conclusion = item.conclusion
                if (conclusion.nightAt != night) {
                    night = conclusion.nightAt
                    append("\n\nНочь: ").append(DreamView.moment(conclusion.nightAt))
                }
                append("\n")
                val dream = item.dream
                if (item.silent || dream == null) {
                    append(SILENT)
                    continue
                }
                if (conclusion.accepted) {
                    append(Conclusion.shown(conclusion.text))
                    // Без пометки прежний ответ выглядел бы новой мыслью этой ночи.
                    if (conclusion.rechecked) append(" — ").append(RECHECKED)
                } else {
                    append("отброшено: «").append(conclusion.text).append("» — ").append(conclusion.reason.orEmpty())
                }
                append("\n    ")
                append(DreamView.brief(dream.kind, item.records.map { it!!.content }))
            }
        }.trimEnd()
    }
}
