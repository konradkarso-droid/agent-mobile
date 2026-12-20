package com.uroboros.will.forge

import java.security.MessageDigest

/**
 * L1: предусловия постановки, не запуск и не приёмка программы.
 * Не читает ФС/репо/ленту, не проверяет истинность evidence или полномочия
 * автора. SHA заказа — объявленная ссылка, не аттестация. Шов обязан дать
 * доверенную редакцию CHECKLIST.md; хэш связывает с ней ответы, но сам
 * по себе не доказывает её происхождение. Не считает, сколько пунктов
 * должно быть у владельца: требует ответов на объявленные в документе.
 * Неподдерживаемая нумерация — явная аномалия; удаление целого последнего
 * пункта из доверенного документа различимо только по смене редакции.
 * Шаг A публикует причины, не вводит отказ. ForgeGates/ForgeRun остаются
 * отдельными механизмами. Никаких дополнительных инференсов.
 */
object ForgeIntake {
    enum class Stage { DISCUSSION, ORDER, PROGON, BOUNDARIES, GATES, PLAN, DRAFT }
    enum class EntryKind { THESIS, OBJECTION, ACCEPTANCE }
    enum class Origin { MODEL, HUMAN, TEMPLATE, UNKNOWN, LOCAL_FILE }

    data class Entry(val author: String, val kind: EntryKind, val claim: String, val evidenceRef: String?)
    data class Record(
        val orderId: String,
        val orderSha: String? = null,
        val deviceCache: Boolean = false,
        val discussion: List<Entry> = emptyList(),
        val singleAgentReason: String? = null,
        val designMd: String = "",
        val checklistMd: String = "",
        val checklistRef: String? = null,
        val progon: Map<Int, String> = emptyMap(),
        val planChanged: Boolean? = null,
        val boundaries: List<String> = emptyList(),
        val silenceChecks: List<String> = emptyList(),
        val isFork: Boolean = false,
        val forkAssumption: String? = null,
        val draftOrigin: Origin = Origin.UNKNOWN,
    )

    private val point = Regex("""^## ([1-9][0-9]*)\.\s+\S.*$""")
    private val heading = Regex("""^#{1,6}\s*.*$""")
    private val numberedHeading = Regex("""^#+\s*[0-9].*$""")
    private val bareNumberedPoint = Regex("""^[0-9]+[.)]\s+\S.*$""")
    private val sha = Regex("""(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})""")

    /** Формат редакции — нумерованные заголовки второго уровня. Иначе исключение,
     * которое [missing] превращает в причину отказа, а не в пустой набор. */
    fun requiredPoints(checklistMd: String): List<Int> {
        val points = mutableListOf<Int>()
        var footer = false
        for (raw in checklistMd.lineSequence()) {
            val line = raw.trim()
            val match = point.matchEntire(line)
            if (match != null) {
                val n = match.groupValues[1].toIntOrNull()
                require(!footer && n == points.size + 1) {
                    "нарушена нумерация: ожидался пункт ${points.size + 1}, найден '$line'"
                }
                points.add(n!!)
            } else if (line == "## Как пользоваться") {
                require(!footer && points.isNotEmpty()) { "неожиданный раздел «Как пользоваться»" }
                footer = true
            } else if (numberedHeading.matches(line) || (!footer && bareNumberedPoint.matches(line)) ||
                (heading.matches(line) && line.startsWith("##") &&
                    (!line.startsWith("###") || !footer))) {
                throw IllegalArgumentException("неподдерживаемый заголовок чек-листа: $line")
            }
        }
        require(points.isNotEmpty()) { "нумерованные пункты не найдены" }
        return points
    }

    /** Хэш точной UTF-8 редакции; изменение даже одного ответа-вопроса различимо. */
    fun checklistRef(checklistMd: String): String = "sha256:" +
        MessageDigest.getInstance("SHA-256").digest(checklistMd.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** Непустые причины до указанной стадии включительно. Ворота вычисляет вызывающий шов. */
    fun missing(
        r: Record?,
        stage: Stage,
        gatesRefused: List<String> = emptyList(),
        plan: List<String>? = null,
    ): List<String> = Stage.entries.take(stage.ordinal + 1).flatMap {
        missingAt(r, it, gatesRefused, plan)
    }

    /** Первая недопущенная стадия; null — все предусловия заполнены (не CI/аттестация). */
    fun next(r: Record?, gatesRefused: List<String> = emptyList(), plan: List<String>? = null): Stage? =
        Stage.entries.firstOrNull { missingAt(r, it, gatesRefused, plan).isNotEmpty() }

    fun warnings(r: Record?): List<String> = buildList {
        if (r != null) {
            if (r.deviceCache) add("заказ: кэш устройства, не источник")
            when (r.planChanged) {
                null -> add("прогон не отметил перестановку плана; перечитать ответы")
                false -> add("прогон не изменил план; перечитать ответы")
                true -> Unit
            }
        }
    }

    private fun missingAt(r: Record?, stage: Stage, gatesRefused: List<String>, plan: List<String>?): List<String> =
        buildList {
            when (stage) {
                Stage.DISCUSSION -> {
                    val entries = r?.discussion.orEmpty().filter {
                        it.author.isNotBlank() && it.claim.isNotBlank() && !it.evidenceRef.isNullOrBlank()
                    }
                    val theses = entries.filter { it.kind == EntryKind.THESIS }
                    if (theses.isEmpty()) add("обсуждение: нет тезиса со ссылкой на evidence")
                    val response = entries.any { reply ->
                        reply.kind != EntryKind.THESIS && theses.any { !it.author.trim().equals(reply.author.trim(), ignoreCase = true) }
                    }
                    if (!response && r?.singleAgentReason.isNullOrBlank())
                        add("обсуждение: нет возражения/принятия другой стороны с evidence или причины одиночного режима")
                }
                Stage.ORDER -> {
                    if (r == null || !ForgeLayout.validOrderId(r.orderId)) add("заказ: нет допустимого id")
                    if (r?.orderSha == null && r?.deviceCache != true) add("заказ: нет SHA источника или явной пометки кэша")
                    if (r?.orderSha != null && !sha.matches(r.orderSha)) add("заказ: некорректный SHA источника")
                    if (ChecklistGraph.parse(r?.designMd.orEmpty()).items.isEmpty())
                        add("заказ: нет размеченного чек-листа шагов")
                }
                Stage.PROGON -> {
                    if (r == null || r.checklistMd.isBlank()) {
                        add("прогон: не передана редакция CHECKLIST.md")
                    } else {
                        val points = try {
                            requiredPoints(r.checklistMd)
                        } catch (e: IllegalArgumentException) {
                            add("аномалия редакции чек-листа: ${e.message}")
                            null
                        }
                        val old = r.checklistRef != null && r.checklistRef != checklistRef(r.checklistMd)
                        if (r.checklistRef.isNullOrBlank()) add("прогон: нет ссылки на редакцию чек-листа")
                        else if (old) add("прогон отвечал на старую редакцию: хэш не совпадает")
                        for (n in points.orEmpty()) {
                            val answer = r.progon[n]?.trim().orEmpty()
                            if (answer.isBlank()) add(if (old) "прогон отвечал на старую редакцию: не отвечен пункт $n" else "прогон: не отвечен пункт $n")
                            else if (answer.startsWith("неприменимо", ignoreCase = true) &&
                                (!answer.substringBefore(':').trim().equals("неприменимо", ignoreCase = true) ||
                                    answer.substringAfter(':', "").isBlank()))
                                add("прогон: пункт $n — «неприменимо» без причины")
                        }
                    }
                }
                Stage.BOUNDARIES -> {
                    if (r?.boundaries.orEmpty().none { it.isNotBlank() }) add("границы: не объявлены")
                    if (r?.silenceChecks.orEmpty().none { it.isNotBlank() }) add("границы: не названы проверки на молчание")
                    if (r?.isFork == true && r.forkAssumption.isNullOrBlank()) add("развилка: отсутствует допущение")
                }
                Stage.GATES -> {
                    addAll(gatesRefused.map { "ворота: $it" })
                    if (plan.isNullOrEmpty()) add("план: топологический порядок не получен (граф не проверен или цикл)")
                    else if (r != null && ChecklistGraph.design(ChecklistGraph.parse(r.designMd)) != plan)
                        add("план: порядок не соответствует графу заказа")
                }
                Stage.PLAN -> Unit // Предыдущие стадии — допуск; planChanged только предупреждение.
                Stage.DRAFT -> if (r == null || r.draftOrigin == Origin.UNKNOWN)
                    add("черновик: происхождение не объявлено")
            }
        }
}
