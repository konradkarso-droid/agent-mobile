package com.uroboros.will.forge

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.util.TextFold

/**
 * Границы частей проектируем до появления файлов. Снизу каждый потребитель
 * должен получить данные нужного вида. Сверху от приёмки должна быть видна
 * каждая часть. Иначе можно написать и проверить код, который никому не нужен.
 */
internal class ApplicationModules private constructor(
    val order: List<Part>, val graph: ChecklistGraph.Graph, val acceptance: Acceptance,
) {
    enum class Data(val label: String) {
        AMOUNTS("суммы расходов"), RECORDS("записи"), TOTAL("итог"), BALANCE("остаток"),
        COST("стоимость"), DISTANCE("расстояние"), VALUE("результат"),
        CHART("диаграмма"), SCREEN("экран"), VERDICT("итог проверки")
    }

    // Требования приходят из постановки. Восстанавливать их из готового
    // графа нельзя — так пропуск целой ветки остался бы незамеченным.
    data class Acceptance(val value: Data, val store: Boolean, val chart: Boolean,
                          val offline: Boolean, val example: String?, val question: String? = null)

    data class Part(
        val id: String, val name: String, val language: String?,
        val inputs: Map<String, Data>, val output: Data, val test: String,
    ) {
        fun describe(): String {
            val from = inputs.values.joinToString(" и ") { it.label }.ifEmpty { "ввод пользователя" }
            val tool = language?.let { " · $it" }.orEmpty()
            return "$name$tool · $from → ${output.label}. $test"
        }
    }

    /** Каждый запуск принадлежит одному плану. Версию меняют при смене кода,
     * инструмента или условий теста. Пропущенная проверка остаётся открытой.
     * Положительное свидетельство может вернуть только внешний проверяющий. */
    class Run internal constructor(private val plan: ApplicationModules) {
        var state = plan.graph
            private set
        private var versions = emptyMap<String, String>()

        fun verify(revisions: Map<String, String>, check: (Part) -> String?) {
            require(revisions.keys.all { it in plan.graph.byId })
            val current = revisions.toMap()
            val dirty = mutableSetOf<String>()
            for (part in plan.order) {
                val revision = current[part.id]
                if (revision.isNullOrBlank() || revision != versions[part.id] ||
                    part.inputs.keys.any { it in dirty }) dirty += part.id
            }
            // Сбрасываем весь затронутый путь до первого вызова. Даже если
            // проверка оборвётся, старой приёмки у новой версии уже нет.
            state = ChecklistGraph.Graph(state.items.map {
                if (it.id in dirty) plan.graph.byId.getValue(it.id) else it
            })
            versions = current
            for (part in plan.order) {
                if (current[part.id].isNullOrBlank() ||
                    ChecklistGraph.state(state, part.id) != ChecklistGraph.State.READY) continue
                if (part.id == "check" && plan.acceptance.example.isNullOrBlank()) continue
                val evidence = check(part) ?: continue
                state = ChecklistGraph.close(state, part.id, evidence) ?: state
            }
        }
    }

    companion object {
        fun connect(parts: List<Part>, acceptance: Acceptance): ApplicationModules? {
            val byId = parts.associate { it.id to it.copy(inputs = it.inputs.toMap()) }
            val screen = byId["result"] ?: return null
            val check = byId["check"] ?: return null
            if (screen.output != Data.SCREEN || check.inputs["result"] != Data.SCREEN ||
                screen.inputs["logic"] != acceptance.value ||
                (screen.inputs["chart"] == Data.CHART) != acceptance.chart ||
                ("store" in check.inputs) != acceptance.store) return null
            if (parts.size != byId.size || byId["check"]?.output != Data.VERDICT ||
                byId["input"]?.inputs?.isEmpty() != true) return null
            for (part in parts) {
                if (part.id != "input" && part.inputs.isEmpty()) return null
                if (part.id != "check" && part.output == Data.VERDICT) return null
                if (part.inputs.any { (source, expected) -> byId[source]?.output != expected }) return null
            }
            val graph = ChecklistGraph.Graph(parts.map {
                val question = if (it.id == "input") acceptance.question else null
                val gate = if (question != null) ChecklistGraph.Gate.HUMAN else ChecklistGraph.Gate.TEST
                ChecklistGraph.Item(it.id, false, gate, it.inputs.keys.toList(), ask = question)
            })
            val ids = ChecklistGraph.design(graph) ?: return null
            val needed = mutableSetOf("check")
            for (id in ids.asReversed()) if (id in needed) needed += byId.getValue(id).inputs.keys
            if (needed != byId.keys) return null
            return ApplicationModules(ids.map { byId.getValue(it) }, graph, acceptance)
        }
    }
}

/**
 * Контракт открытого примера для приёмки. Каждая часть записи должна
 * разобраться целиком. Сходство слов годится только для уточнения роли.
 * Без загруженных словарей остаются явные названия и формы числительных.
 */
internal object ExampleFields {
    enum class Role(val title: String, vararg names: String) {
        START("было", "в начале", "изначально", "начальный остаток"),
        IN("приход", "пришло", "поступило", "поступление", "получили", "завезли", "привезли",
            "доставили", "приняли", "получено", "завезено", "привезено"),
        OUT("списание", "списано", "списали", "выдали", "израсходовали", "потратили", "отпустили"),
        REQUEST("попытка списать", "попытались списать", "списать"),
        REFUSAL("отказ в списании"),
        BALANCE("осталось", "остаток", "конечный остаток", "итог", "итого"),
        PRICE("цена", "цена за штуку", "цена за единицу"),
        COUNT("количество", "количество штук", "купили", "взяли"),
        COST("стоимость", "стоимость покупки", "сумма", "итого", "итог", "всего"),
        SPEED("скорость", "с постоянной скоростью"),
        TIME("время", "время в пути", "длительность"),
        DISTANCE("расстояние", "путь", "пройдено", "проехали", "итог");

        val labels = listOf(title, *names)
    }

    data class Field(val role: Role, val value: Long, val unit: String?, val text: String)

    private val spaces = Regex("""\s+""")
    private val digits = Regex("""[0-9]{1,18}""")
    private val word = Regex("""[а-я]+""")
    private val separator = Regex("""[,;]|→|->|(?<!\p{L})и(?!\p{L})""")
    private val lead = Regex("""^(?:например|если)(?!\p{L})[,:]?\s*""")
    private const val N = "([0-9]{1,18})"
    private val stockFormula = Regex("""$N\s*\+\s*$N\s*[-−]\s*$N\s*=\s*$N""")
    private val productFormula = Regex("""$N\s*[*×]\s*$N\s*=\s*$N""")
    private val measures = mapOf(
        "шт" to setOf("единиц", "единица", "единицы", "ед", "шт", "штук", "штука", "штуки"),
        "кг" to setOf("кг", "килограммов", "килограмм", "килограмма"),
        "руб" to setOf("руб", "₽", "рубль", "рублей", "рубля"),
        "км/ч" to setOf("км/ч"), "ч" to setOf("ч", "час", "часа", "часов"),
        "км" to setOf("км", "километр", "километров", "километра"),
    )
    private val movements = mapOf(
        "завезти" to Role.IN, "привезти" to Role.IN, "доставить" to Role.IN, "получить" to Role.IN,
        "поступить" to Role.IN, "прийти" to Role.IN, "списать" to Role.OUT, "выдать" to Role.OUT,
        "израсходовать" to Role.OUT, "потратить" to Role.OUT, "отпустить" to Role.OUT,
    )

    // Единицы можно прибавить только к целому десятку. Не соединяем два
    // самостоятельных числа, не удаляем знаки, дробную часть или ведущий текст.
    fun number(text: String): Long? {
        if (digits.matches(text)) return text.toLong()
        val words = text.split(' ')
        if (words.size !in 1..2) return null
        val first = RiskTrigger.wordNumber(words.first()) ?: return null
        if (words.size == 1) return first.toLong()
        val last = RiskTrigger.wordNumber(words.last()) ?: return null
        return if (first in 20..90 && first % 10 == 0 && last in 1..9) (first + last).toLong() else null
    }

    fun normalize(text: String) = spaces.replace(TextFold.fold(text.trim()), " ").removeSuffix(".")

    private fun role(label: String, roles: List<Role>, dictionary: LemmaDictionary?): Role? {
        roles.singleOrNull { label in it.labels }?.let { return it }
        if (dictionary == null || !word.matches(label) || Role.IN !in roles) return null
        // «Спишут» и «списали» различаются. Только однозначное прошедшее время.
        val analysis = dictionary.analyze(label)
        if (analysis.isEmpty() || analysis.any { "past" !in it.tags || it.partOfSpeech != "VERB" }) return null
        val root = analysis.map { it.lemma }.distinct().singleOrNull() ?: return null
        return movements[root]
    }

    fun field(text: String, roles: List<Role>, dictionary: LemmaDictionary? = LemmaHolder.loaded): Field? {
        val parts = normalize(text).split(' ')
        if (parts.size !in 2..6) return null
        val unit = measures.entries.firstOrNull { parts.last().removeSuffix(".") in it.value }?.key
        val end = parts.size - if (unit == null) 0 else 1
        for (size in 1..2) {
            if (end <= size) continue
            val n = number(parts.subList(end - size, end).joinToString(" ")) ?: continue
            val label = parts.take(end - size).joinToString(" ")
            val role = role(label, roles, dictionary) ?: continue
            val allowed = when (role) {
                Role.PRICE, Role.COST -> unit == "руб"
                Role.COUNT -> unit == "шт"
                Role.SPEED -> unit == "км/ч"
                Role.TIME -> unit == "ч"
                Role.DISTANCE -> unit == "км"
                else -> unit == "шт" || unit == "кг"
            }
            if (unit != null && !allowed) return null
            return Field(role, n, unit, text)
        }
        return null
    }

    fun formula(text: String, stock: Boolean): List<String>? =
        (if (stock) stockFormula else productFormula).matchEntire(text)?.groupValues?.drop(1)

    fun body(text: String) = normalize(text).replaceFirst(lead, "")
    fun parts(text: String) = separator.split(text).map { it.trim() }

    // Неизвестный глагол не определяет знак операции. Вектор подсказывает
    // формулировку вопроса и не меняет ни поля примера, ни приёмку.
    fun hint(item: String, semantic: SemanticFeatures?): String? {
        val label = item.substringBefore(' ')
        if (semantic == null || !word.matches(label) || number(item.substringAfter(' ')) == null) return null
        val token = semantic.words(listOf(label)).singleOrNull() ?: return null
        val nearby = semantic.words(movements.keys)
        // Порог взят из отбора тем ChatTaskPlan. Здесь он влияет только на вопрос.
        if (!semantic.matches(token, nearby, 0.60)) return null
        return "Что значит «$label» в этом примере — приход или списание?"
    }
}
