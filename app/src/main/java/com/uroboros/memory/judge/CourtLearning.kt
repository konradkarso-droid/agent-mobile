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

/** Прогноз риска после сохранения спора. У промаха неизвестна
 * причина. Поэтому нельзя превращать отметку человека в ответ «кто» или
 * «когда». Очередь, вопрос на экране и вердикт не зависят от прогноза. */
internal object CourtLearning {
    data class Candidate(val first: Long, val second: Long, val group: String)

    /** Слова, номера и имена на диск не переносим. Отпечатки нужны для
     * повторного сопоставления с текущими строками, не для анонимизации. */
    data class Forecast(
        val key: String, val group: String, val at: Long, val proposedBy: String?,
        val warned: Boolean, val firstReview: Long? = null,
        val sample: String? = null,
    )

    /** Автоматический контроль отвечает на другой вопрос. Ни один его
     * исход не является отметкой владельца или подтверждением вердикта. */
    data class Independent(
        val available: Boolean, val checked: Int = 0, val varied: Int = 0,
        val gains: Int = 0, val losses: Int = 0, val waiting: Int = 0,
        val vetoed: Int = 0, val incomplete: Int = 0, val unmatched: Int = 0,
        val spectrumAvailable: Boolean = false, val opposite: Int = 0, val together: Int = 0, val ordered: Int = 0,
    ) {
        val applicable get() = checked + waiting + vetoed + incomplete

        fun summary() = buildString {
            append("Без оценок · ")
            when {
                !available -> append("нет данных для сверки.")
                checked > 0 -> {
                    append("проверено $checked, различие подтвердилось в $varied.")
                    append("\nИз них замечено заранее $gains. Ложных тревог $losses.")
                    append("\nСовпадений без опыта ${checked - varied}, с опытом ${checked - varied + gains - losses}.")
                }
                waiting + vetoed + incomplete == 0 -> append("нет подходящих прогнозов.")
                else -> append("пока нет проверенных прогнозов.")
            }
            if (available && applicable + unmatched > 0)
                append("\nСверка по переписке возможна для $applicable из ${applicable + unmatched} прогнозов.")
            if (available && !spectrumAvailable) append("\nСпектрометр · векторы не загружены.")
            if (spectrumAvailable) {
                append("\nСпектрометр · разные направления $opposite, одно направление $together, разные уровни $ordered.")
            }
            if (waiting > 0) append("\nЖдут сообщений с номером, версией или датой · $waiting.")
            if (vetoed > 0) append("\nСверка не прошла · $vetoed.")
            if (incomplete > 0) append("\nЗа пределами выборки · $incomplete.")
        }
    }

    data class Result(
        val forecasts: List<Forecast>, val evaluated: Int, val misses: Int,
        val gains: Int, val losses: Int, val shared: Int, val ignored: Int,
        val independent: Independent,
    ) {
        fun summary() = buildString {
            appendLine("Обучение · прогнозов ${forecasts.size}")
            appendLine(independent.summary())
            append("С оценкой владельца · $evaluated")
            if (evaluated > 0) {
                val ordinary = evaluated - misses
                append("\nСовпало с оценкой владельца · без опыта $ordinary, с опытом ${ordinary + gains - losses}.")
                append("\nЗаранее замечено промахов $gains из $misses · ложных предупреждений $losses.")
            } else if (forecasts.isEmpty()) append(". Пока нет подходящих новых споров.")
            else append(". Отметка необязательна.")
            if (shared > 0) append("\nС общими записями пропущено $shared.")
            if (ignored > 0) append("\nБез прогноза до оценки или с неверным временем · $ignored.")
        }
    }

    internal fun digest(vararg parts: String): String {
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

    private enum class Signal { ORDINARY, ATTENTION }
    private val outcomes = Signal.entries.toList()
    private data class Event(val at: Long, val number: Int, val outcome: Signal? = null)

    /** Сначала воспроизводим только ранее сделанные прогнозы. Отметка
     * владельца имеет приоритет над косвенным наблюдением и не суммируется
     * с ним. Снятая отметка убирает ручную поддержку,
     * изменённая занимает прежнее место. Сами прогнозы остаются прежними.
     * Пакет новых пар целиком открывается до получения их оценок. */
    fun observe(
        print: String, prior: List<Forecast>, rows: List<JudgeVerdict>, candidates: List<Candidate>, now: Long,
        witness: CourtWitness? = null,
    ): Result {
        require(rows.size <= CourtShadow.SNAPSHOT_LIMIT && prior.size <= CourtShadow.SNAPSHOT_LIMIT)
        require(now > 0 && prior.all { it.at <= now && (it.firstReview ?: it.at) <= now })
        val current = rows.filter { it.loadFingerprint == print && it.firstId in 1 until it.secondId &&
            it.verdict == MemoryJudge.Verdict.DISPUTE.name && it.forward == "1" && it.backward == "1" &&
            it.judgedAt in 1..now }.associateBy(::key)
        val forecasts = mutableListOf<Forecast>()
        val events = mutableListOf<Event>()
        var ignored = 0
        var shared = 0
        var evaluated = 0
        var misses = 0
        var gains = 0
        var losses = 0
        var independent = Independent(witness != null, spectrumAvailable = witness?.spectrumAvailable == true)
        // Исходные реплики не могут служить последующей проверкой.
        val roots = prior.mapNotNull { current[it.key] }.flatMap { listOf(it.firstId, it.secondId) }
        val reserved = roots.toMutableSet()
        require(reserved.size == roots.size)
        for (f in prior) {
            val row = current[f.key] ?: continue
            val n = forecasts.size
            events.add(Event(f.at, n))
            val mark = when (row.humanVerdict) {
                HumanVerdict.CONFIRMED.name -> Signal.ORDINARY
                HumanVerdict.MISS.name -> Signal.ATTENTION
                else -> null
            }
            // Резервируем входы и для случаев с оценкой. Иначе её появление
            // передало бы уже использованный контроль другому прогнозу.
            val trial = witness?.assess(row, f, now, reserved)
            val reviewed = row.reviewedAt
            if (mark != null && reviewed != null && reviewed > f.at && reviewed < now) {
                val at = f.firstReview ?: reviewed
                forecasts.add(f.copy(firstReview = at))
                events.add(Event(at, n, mark))
                evaluated++
                if (mark == Signal.ATTENTION) {
                    misses++
                    if (f.warned) gains++
                } else if (f.warned) losses++
            } else if (row.humanVerdict != HumanVerdict.UNREVIEWED.name || reviewed != null) {
                ignored++
                forecasts.add(f)
            } else {
                val proof = trial?.proof
                forecasts.add(if (proof != null) f.copy(sample = proof.stamp) else f)
                independent = with(independent) {
                    when {
                        trial == null -> if (available) copy(unmatched = unmatched + 1) else this
                        trial.incomplete -> copy(incomplete = incomplete + 1)
                        trial.veto || proof == null && f.sample != null -> copy(vetoed = vetoed + 1)
                        proof == null -> copy(waiting = waiting + 1)
                        else -> {
                            events.add(Event(proof.at, n, if (proof.varied) Signal.ATTENTION else Signal.ORDINARY))
                            copy(checked = checked + 1, varied = varied + (if (proof.varied) 1 else 0),
                                opposite = opposite + (if (proof.relation == CourtDirection.Relation.OPPOSITE) 1 else 0),
                                together = together + (if (proof.relation == CourtDirection.Relation.SAME) 1 else 0),
                                ordered = ordered + (if (proof.relation == CourtDirection.Relation.ORDERED) 1 else 0),
                                gains = this.gains + (if (proof.varied && f.warned) 1 else 0),
                                losses = this.losses + (if (!proof.varied && f.warned) 1 else 0))
                        }
                    }
                }
            }
        }

        val histories = mutableMapOf<String, LessonHistory<Signal>>()
        fun history(group: String) = histories.getOrPut(group) {
            LessonHistory(StreamKey(group, print, "наблюдение"), outcomes, outcomes.toSet())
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
                LessonHistory.Hint(ids[it]?.toLong() ?: -1L, Signal.ATTENTION)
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
            if (row.firstId in reserved || row.secondId in reserved) {
                shared++
                continue
            }
            reserved.add(row.firstId)
            reserved.add(row.secondId)
            // Отчёт по только что открытым прогнозам не ждёт второго
            // запуска. Будущих наблюдений в этом же снимке быть не может.
            val supported = witness?.group(row)
            if (witness != null) independent = with(independent) {
                if (supported != null) copy(waiting = waiting + 1) else copy(unmatched = unmatched + 1)
            }
            val group = supported ?: candidate.group
            val memory = history(group)
            val proposed = memory.hint?.takeIf { it.value == Signal.ATTENTION }?.let {
                forecasts[it.pair.toInt()].key
            }
            val warned = memory.open(forecasts.size.toLong()).first() == 1
            forecasts.add(Forecast(key, group, now, proposed, warned))
        }
        return Result(forecasts, evaluated, misses, gains, losses, shared, ignored, independent)
    }
}
