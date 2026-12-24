package com.uroboros.memory.judge

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.judge.lab.ForgeReview
import com.uroboros.memory.judge.lab.LessonHistory
import com.uroboros.memory.judge.lab.StreamKey
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.Place
import java.security.MessageDigest
import java.util.Base64

/** Прогноз оценки владельца после сохранения спора. У промаха неизвестна
 * причина. Поэтому нельзя превращать отметку человека в ответ «кто» или
 * «когда». Очередь, вопрос на экране и вердикт не зависят от прогноза. */
internal object CourtLearning {
    data class Candidate(val first: Long, val second: Long, val group: String)

    /** Слова, номера и имена на диск не переносим. Отпечатки нужны для
     * повторного сопоставления с текущими строками, не для анонимизации. */
    data class Forecast(
        val key: String, val group: String, val at: Long, val proposedBy: String?,
        val warned: Boolean, val firstReview: Long? = null,
    )

    data class Result(
        val forecasts: List<Forecast>, val evaluated: Int, val misses: Int,
        val gains: Int, val losses: Int, val shared: Int, val ignored: Int,
    ) {
        fun summary() = buildString {
            append("Обучение · прогнозов ${forecasts.size}, проверено $evaluated")
            if (evaluated > 0) {
                val ordinary = evaluated - misses
                append("\nСовпало с оценкой владельца · без опыта $ordinary, с опытом ${ordinary + gains - losses}.")
                append("\nЗаранее замечено промахов $gains из $misses · ложных предупреждений $losses.")
            } else if (forecasts.isEmpty()) append(". Пока нет подходящих новых споров.")
            else append(". Жду последующих оценок владельца.")
            if (shared > 0) append("\nС общими записями пропущено $shared.")
            if (ignored > 0) append("\nБез прогноза до оценки или с неверным временем · $ignored.")
        }
    }

    private fun digest(vararg parts: String): String {
        val bytes = parts.joinToString("") { "${it.length}:$it" }.toByteArray()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    /** На экране нет ключа отдельной сессии. Граница здесь — канал,
     * состав авторов, метки записей и тип вопроса. В группе нет надёжного
     * ключа ветки. Зависимая реплика не даёт самостоятельного основания. */
    fun candidate(a: Sticker, b: Sticker, check: ForgeReview.Check?, ownerKey: String?): Candidate? {
        if (check in setOf(ForgeReview.Check.LINK, ForgeReview.Check.CLAIM)) return null
        if (a.place != b.place || a.chat != b.chat || a.id <= 0 || b.id <= 0 || a.id == b.id) return null
        when (a.place) {
            null, Place.SCREEN.name -> if (a.chat != null || a.speaker != null || b.speaker != null) return null
            Place.DIRECT.name -> if (a.chat.isNullOrBlank() || a.speaker.isNullOrBlank() ||
                b.speaker.isNullOrBlank() || a.speaker != b.speaker) return null
            else -> return null
        }
        val authors = listOf(a, b).map {
            if (it.basedOnId != null || it.reviewPending || it.rejectedAt != null || it.tag.isBlank() ||
                it.source !in listOf(SourceKind.USER_STATED.name, SourceKind.AGENT_INFERRED.name)) return null
            val id = Coordinates.speakerOf(it, ownerKey)?.id ?: return null
            digest(id, it.speaker.orEmpty(), it.source, it.tag)
        }.sorted()
        val group = digest(a.place.orEmpty(), a.chat.orEmpty(), authors[0], authors[1], check?.name.orEmpty())
        return Candidate(minOf(a.id, b.id), maxOf(a.id, b.id), group)
    }

    private fun key(row: JudgeVerdict) = digest(row.loadFingerprint, row.firstId.toString(),
        row.secondId.toString(), row.judgedAt.toString())

    private val outcomes = listOf(HumanVerdict.CONFIRMED, HumanVerdict.MISS)
    private data class Event(val at: Long, val number: Int, val outcome: HumanVerdict? = null)

    /** Сначала воспроизводим только ранее сделанные прогнозы. Источник
     * оценки — текущая строка суда. Снятая отметка убирает поддержку,
     * изменённая занимает прежнее место. Сами прогнозы остаются прежними.
     * Пакет новых пар целиком открывается до получения их оценок. */
    fun observe(
        print: String, prior: List<Forecast>, rows: List<JudgeVerdict>, candidates: List<Candidate>, now: Long,
    ): Result {
        require(rows.size <= CourtShadow.SNAPSHOT_LIMIT && prior.size <= CourtShadow.SNAPSHOT_LIMIT)
        require(now > 0 && prior.all { it.at <= now && (it.firstReview ?: it.at) <= now })
        val current = rows.filter { it.loadFingerprint == print && it.firstId in 1 until it.secondId &&
            it.verdict == MemoryJudge.Verdict.DISPUTE.name && it.forward == "1" && it.backward == "1" &&
            it.judgedAt in 1..now }.associateBy(::key)
        val forecasts = mutableListOf<Forecast>()
        val used = mutableSetOf<Long>()
        val events = mutableListOf<Event>()
        var ignored = 0
        var shared = 0
        var evaluated = 0
        var misses = 0
        var gains = 0
        var losses = 0
        for (f in prior) {
            val row = current[f.key] ?: continue
            require(used.add(row.firstId) && used.add(row.secondId))
            val n = forecasts.size
            events.add(Event(f.at, n))
            val mark = outcomes.singleOrNull { it.name == row.humanVerdict }
            val reviewed = row.reviewedAt
            if (mark != null && reviewed != null && reviewed > f.at && reviewed < now) {
                val at = f.firstReview ?: reviewed
                forecasts.add(f.copy(firstReview = at))
                events.add(Event(at, n, mark))
                evaluated++
                if (mark == HumanVerdict.MISS) {
                    misses++
                    if (f.warned) gains++
                } else if (f.warned) losses++
            } else {
                if (row.humanVerdict != HumanVerdict.UNREVIEWED.name || reviewed != null) ignored++
                forecasts.add(f)
            }
        }

        val histories = mutableMapOf<String, LessonHistory<HumanVerdict>>()
        fun history(group: String) = histories.getOrPut(group) {
            LessonHistory(StreamKey(group, print, "оценка спора"), outcomes, outcomes.toSet())
        }
        val ids = forecasts.indices.associateBy { forecasts[it].key }
        // При совпавших часах не даём подсказку из одновременного ответа.
        events.sortWith(compareBy<Event> { it.at }.thenBy { it.outcome != null })
        for (event in events) {
            val f = forecasts[event.number]
            val memory = history(f.group)
            val index = event.number.toLong()
            if (event.outcome != null) memory.finish(index, event.outcome)
            else memory.open(index, f.proposedBy?.let {
                LessonHistory.Hint(ids[it]?.toLong() ?: -1L, HumanVerdict.MISS)
            })
        }

        val offered = candidates.associateBy { it.first to it.second }
        for ((key, row) in current.entries.sortedBy { it.value.judgedAt }) {
            if (key in ids) continue
            val candidate = offered[row.firstId to row.secondId] ?: continue
            if (row.humanVerdict != HumanVerdict.UNREVIEWED.name || row.reviewedAt != null) {
                ignored++
                continue
            }
            if (row.firstId in used || row.secondId in used) {
                shared++
                continue
            }
            used.add(row.firstId)
            used.add(row.secondId)
            val memory = history(candidate.group)
            val proposed = memory.hint?.takeIf { it.value == HumanVerdict.MISS }?.let {
                forecasts[it.pair.toInt()].key
            }
            val warned = memory.open(forecasts.size.toLong()).first() == 1
            forecasts.add(Forecast(key, candidate.group, now, proposed, warned))
        }
        return Result(forecasts, evaluated, misses, gains, losses, shared, ignored)
    }
}
