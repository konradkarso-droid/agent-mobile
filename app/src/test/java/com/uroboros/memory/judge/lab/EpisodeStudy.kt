package com.uroboros.memory.judge.lab

import com.uroboros.memory.Sticker
import com.uroboros.memory.nav.LemmaDictionary

/** Обмен на стенде. Пакет описывает один полный отрезок прямых высказываний.
 * На выходе только номера строк, этапы пересмотра и причина остановки. */
internal object EpisodeStudy {
    fun run(words: LemmaDictionary, input: String, control: EpisodeCourt.Control = EpisodeCourt.Control.ONE): String {
        val lines = input.removeSuffix("\n").removeSuffix("\r").lines()
        require(lines.size in 1..128)
        val rows = lines.map { line ->
            val t = line.split('\t')
            require(t.size == 9 && t[7] in listOf("0", "1") && t[8].isNotBlank())
            val key = StreamKey(t[2], t[3], t[4])
            fun optional(field: String) = field.takeUnless { it == "-" }?.toLong()?.also { require(it > 0) }
            val row = Sticker(id = t[0].toLong(), createdAt = t[1].toLong(), content = t[8], speaker = key.author)
            EpisodeCourt.Turn(key, row, optional(t[5]), optional(t[6]), t[7] == "1")
        }
        return buildString {
            for (step in EpisodeCourt(words).replay(rows, complete = true, control = control)) {
                append("${step.at} · ${step.state.message}")
                step.target?.let { append(" · ответ на $it") }
                when (step.change) {
                    EpisodeCourt.Change.REPLACED -> append(" · поправка подтверждена")
                    EpisodeCourt.Change.RESTORED -> append(" · прежняя версия подтверждена")
                    else -> Unit
                }
                if (step.basis.isNotEmpty()) append(" · основания " + step.basis.joinToString())
                appendLine()
            }
        }
    }

    fun verify(words: LemmaDictionary) {
        val sample = listOf(
            "1 1 А чат тема - 11 0" to "Сборка №3. Если тест завершён, то отчёт готов.",
            "2 2 А чат тема 1 12 0" to "Тест завершён.",
            "3 3 А чат тема 2 13 0" to "Отчёт не готов.",
            "4 4 А чат тема 3 13 0" to "Поправка. Отчёт готов.",
            "5 5 А чат тема 4 14 0" to "Проверка. Отчёт готов.",
        ).joinToString("\n") { (head, text) -> head.replace(' ', '\t') + "\t" + text }
        val report = run(words, sample)
        check(EpisodeCourt.State.VETO.message in report &&
            EpisodeCourt.State.SUSPENDED.message in report && EpisodeCourt.State.FIT.message in report)
    }
}
