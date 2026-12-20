package com.uroboros.will.forge

/**
 * Предварительная сверка заказа. Шов чтения — только assets/forge-orders,
 * сформированные из одного Git-коммита. Реплика выбирает id, но не поставляет
 * документы, SHA, роль говорящего или ответы. Подмена кэша не меняет источник.
 * Подпись APK, авторство, истинность evidence и актуальность относительно
 * удалённой ветки здесь не проверяются. Доступен только снимок этой сборки.
 * Успешная сверка до BOUNDARIES не разрешает составление плана или запуск.
 */
object ForgeOrder {
    private const val OPEN = "~~~forge-intake"
    private val id = Regex("""(?:docs/orders/|заказ(?:а|у|е)?\s+)([a-z0-9][a-z0-9-]{2,63})(?:\.md)?(?=$|[\s?!.])""")
    private val pin = Regex("""checklist:\s*(sha256:[a-f0-9]{64})""")
    private val answer = Regex("""([1-9][0-9]*)\.\s*(.*)""")

    fun mentionsOrder(text: String) = id.containsMatchIn(text.lowercase())

    fun selectedId(text: String): String? =
        id.findAll(text.lowercase()).singleOrNull()?.groupValues?.get(1)?.takeIf(ForgeLayout::validOrderId)

    fun requested(text: String): String? {
        if (text.length > 300 || '\n' in text || "://" in text) return null
        val lower = text.lowercase()
        if ("постановк" !in lower && "чек-лист" !in lower && "допуск" !in lower) return null
        if (!Regex("провер|свер|готов|покаж|хватает|заполн").containsMatchIn(lower) ||
            Regex("запуст|выполн|составь|исправ|добав|перепиш|измени|создай").containsMatchIn(lower)) return null
        return selectedId(lower)
    }

    data class Check(
        val record: ForgeIntake.Record, val points: List<Int>, val missing: List<String>,
        val draft: String?, val material: String?, val newFiles: String?,
        val dependencies: List<String> = emptyList(), val rename: String? = null,
    ) {
        fun summary(): String = buildString {
            appendLine("Постановка ${record.orderId} · " + if (missing.isEmpty()) "условия до ворот заполнены" else "есть препятствия")
            appendLine("Снимок репозитория в APK · ${record.orderSha?.take(12)}")
            appendLine("Ссылка заказа: ${record.checklistRef}")
            appendLine("CHECKLIST.md в сборке: " + ForgeIntake.checklistRef(record.checklistMd))
            appendLine("Обсуждение: ${record.discussion.size} записей. Ответов по номерам: " +
                points.count { !record.progon[it].isNullOrBlank() } + "/" + points.size)
            missing.forEach { appendLine("• $it") }
            ForgeIntake.warnings(record).forEach { appendLine("Предупреждение: $it") }
            append("Ссылки на свидетельства не проверены. Ворота, план и сборка не запускались.")
        }
    }

    fun read(orderId: String, asset: (String) -> String): Check {
        require(ForgeLayout.validOrderId(orderId)) { "Недопустимый id заказа" }
        val sha = asset("revision").trim()
        val checklist = asset("CHECKLIST.md")
        val points = ForgeIntake.requiredPoints(checklist)
        val design = asset("$orderId.md")
        val lines = design.lines().map(String::trim)
        val pins = lines.filter { it.startsWith("checklist:", ignoreCase = true) }
        val ref = pins.singleOrNull()?.let { pin.matchEntire(it)?.groupValues?.get(1) }
        require(ref != null) { "Ожидается одна строка checklist с SHA-256 редакции" }
        val start = lines.indexOf(OPEN)
        val end = lines.lastIndexOf("~~~")
        require(start >= 0 && end > start && lines.count { it == OPEN } == 1 && lines.count { it == "~~~" } == 1) {
            "Отсутствует или повреждён блок постановки"
        }
        val entries = mutableListOf<ForgeIntake.Entry>()
        val answers = mutableMapOf<Int,String>()
        val fields = mutableMapOf<String,String>()
        val boundaries = mutableListOf<String>()
        val checks = mutableListOf<String>()
        for (i in start+1 until end) {
            val line = lines[i]
            if (line.isBlank()) continue
            val point = answer.matchEntire(line)
            if (point != null) {
                val n = point.groupValues[1].toInt()
                require(answers.put(n, point.groupValues[2].trim()) == null) { "Повтор ответа на пункт $n" }
                continue
            }
            val key = line.substringBefore(':')
            val value = line.substringAfter(':',"").trim()
            require(value.isNotEmpty()) { "Пустое поле, строка ${i+1}" }
            when (key) {
                "THESIS","OBJECTION","ACCEPTANCE" -> {
                    val parts = value.split('|').map(String::trim)
                    require(parts.size == 3 && parts.all(String::isNotEmpty)) { "Нужны автор, тезис и ссылка, строка ${i+1}" }
                    entries += ForgeIntake.Entry(parts[0], ForgeIntake.EntryKind.valueOf(key),parts[1],parts[2])
                }
                "boundary" -> boundaries.add(value)
                "silence" -> checks.add(value)
                "solo","fork","assumption","changed","origin","draft","material","new-files","dependencies","rename" ->
                    require(fields.put(key,value) == null) { "Повтор поля $key" }
                else -> error("Неизвестное поле постановки, строка ${i+1}")
            }
        }
        fun flag(name: String) = when (fields[name]) {
            "yes" -> true
            "no" -> false
            else -> error("Поле $name требует yes или no")
        }
        val record = ForgeIntake.Record(orderId, orderSha = sha, deviceCache = true,
            discussion = entries, singleAgentReason = fields["solo"], designMd = design,
            checklistMd = checklist, checklistRef = ref, progon = answers,
            planChanged = fields["changed"]?.let { flag("changed") },
            boundaries = boundaries, silenceChecks = checks, isFork = flag("fork"),
            forkAssumption = fields["assumption"],
            draftOrigin = ForgeIntake.Origin.valueOf(fields["origin"] ?: "UNKNOWN"))
        val missing = buildList {
            if (!sha.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}"))) add("Нет точного коммита источника")
            addAll(ForgeIntake.missing(record,ForgeIntake.Stage.BOUNDARIES))
            for (extra in answers.keys - points.toSet()) add("В этой редакции нет пункта $extra")
        }
        return Check(record, points, missing, fields["draft"], fields["material"], fields["new-files"],
            fields["dependencies"]?.split(',').orEmpty(), fields["rename"])
    }
}
