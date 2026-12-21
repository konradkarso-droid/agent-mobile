package com.uroboros.will.tasks

import com.uroboros.memory.nav.LemmaHolder
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.util.TextFold
import com.uroboros.will.forge.ForgeRepair
import com.uroboros.will.forge.TaskExamples

/**
 * Только разговор владельца в приложении. Сходство слов выбирает вопрос, но не
 * ответ за человека. Итог можно лишь показать в обычном подтверждении Кузницы.
 * На телефоне проверяем одно целое число или одну строку. Диалог живёт до
 * ухода с экрана, без записи ответов в очередь поручений или историю модели.
 */
internal class ForgeDialogue {
    data class Reply(val message: String, val task: String? = null, val selected: String? = null)
    private data class Draft(val goal: String, val selected: String?, val numbers: Boolean? = null,
                             val example: String? = null)

    private var draft: Draft? = null
    val active get() = draft != null

    fun clear() { draft = null }

    /** Ссылку передаёт только системный выбор файла. Реплика не может её назначить. */
    fun askGoal(selected: String? = null): Reply {
        draft = Draft("", selected)
        return Reply(if (selected == null) "Что должна делать функция? Опиши своими словами."
            else "Что должна делать исправленная функция? Опиши своими словами. Работаю с копией.")
    }

    private fun ask(next: Draft): Reply {
        draft = next
        val numbers = next.numbers
        val question = when {
            numbers == null -> "С чем работает функция — с числом или с текстом?"
            next.example == null -> if (numbers) "Какой результат нужен для числа 3?"
                else "Что должно получиться из « Ёж »? Пробелы по краям тоже учитываются."
            else -> "Вот как я понял задачу.\n${next.goal}\n${next.example}\n" +
                "Проверим на другом примере. Ответ не передам модели. " +
                if (numbers) "Что должно получиться для −7?"
                else "Что должно получиться из « ЛЁН »? Пробелы по краям тоже учитываются."
        }
        return Reply(question)
    }

    private fun goal(text: String, selected: String?): Reply {
        if (!ForgeRepair.validTask(text)) return Reply("Слишком длинная задача. Опиши её короче.")
        // Готовую ручную постановку по-прежнему проверит ForgeAdmission.
        if (TaskExamples.marked(text)) {
            clear()
            return Reply("Проверю указанные примеры перед подтверждением.", text, selected)
        }
        val folded = TextFold.fold(text)
        val words = Regex("""\p{L}+""").findAll(folded).map { it.value }.toList()
        // Образцы зафиксированы независимо от генератора. Любая непонятая
        // оговорка оставляет выбор примеров за человеком.
        val sample = preset(words, folded)
        if (sample != null) {
            val (shown, held) = sample
            val task = "$text\nПримеры: $shown\nКонтроль: $held"
            if (ForgeRepair.validTask(task) && TaskExamples.parse(task)?.controlCount == 1) {
                clear()
                return Reply("Проверю $shown. Отдельно проверю $held. Оба условия покажу перед сборкой.", task, selected)
            }
        }
        return ask(Draft(text, selected, kind(text)))
    }

    private fun preset(words: List<String>, folded: String): Pair<String, String>? {
        if (folded.any { !it.isLetter() && it !in " ,.!-" }) return null
        val content = words.filterNot { it in framing }
        fun only(vararg stems: String) = content.isNotEmpty() &&
            content.all { word -> stems.any { word.startsWith(it) } }
        return when {
            only("удво", "удваива", "числ", "целое") &&
                content.any { it.startsWith("удво") || it.startsWith("удваива") } ->
                "3 → 6, 0 → 0" to "-7 → -14"
            only("пробел", "края", "строк", "текст", "убер", "убир", "удал", "обрез") &&
                content.any { it.startsWith("пробел") } && "краям" in content &&
                content.any { it.startsWith("убер") || it.startsWith("убир") || it.startsWith("удал") || it.startsWith("обрез") } ->
                "« Ёж » → «Ёж», «а б» → «а б»" to "« ЛЁН » → «ЛЁН»"
            only("перев", "прив", "строк", "текст", "нижн", "регистр") &&
                content.any { it.startsWith("нижн") } && content.any { it.startsWith("регистр") } ->
                "« Ёж » → « ёж »" to "«ЛЁН» → «лён»"
            only("перев", "прив", "строк", "текст", "верхн", "регистр") &&
                content.any { it.startsWith("верхн") } && content.any { it.startsWith("регистр") } ->
                "« Ёж » → « ЁЖ »" to "«лён» → «ЛЁН»"
            else -> null
        }
    }

    private val framing = setOf("мне", "такую", "такая", "хочу", "нужна", "напиши", "создай", "сделай",
        "функция", "функцию", "которая", "чтобы", "в", "на", "по", "у", "из", "для",
        "кузница", "кузнице", "пожалуйста", "бы", "я", "хотел", "хотела", "хотелось", "простую", "простая")

    /** Начало уже распознано ChatTaskPlan. Постороннюю реплику возвращаем обычному чату. */
    fun receive(text: String, build: Boolean): Reply? {
        val phrase = text.trim()
        val previous = draft
        if (build) return goal(phrase, previous?.takeIf { it.goal.isEmpty() }?.selected)
        if (previous == null) return null
        val folded = TextFold.fold(phrase).trimEnd('.', '!')
        val words = Regex("""\p{L}+""").findAll(folded).map { it.value }.toList()
        val forms = words.flatMap { listOf(it) + LemmaHolder.loaded?.lemmas(it).orEmpty() }.toSet()
        if (words.any { it in setOf("отмена", "отмени", "передумал", "передумала", "стоп", "отбой") } ||
            ("не" in words && forms.any { it in setOf("надо", "нужно", "нужна", "хочу", "стоит", "будем") })) {
            clear()
            return Reply("Оставил задачу. Сборку не запускал.")
        }
        if (folded in setOf("да", "нет", "ага", "ладно")) return if (folded == "нет") askGoal(previous.selected)
            else if (previous.goal.isEmpty()) askGoal(previous.selected) else ask(previous)
        if (words.firstOrNull() in setOf("нет", "лучше", "вместо", "точнее", "поправка") ||
            folded.startsWith("я имел в виду") || folded.startsWith("я имела в виду")) {
            val correction = phrase.substringAfter(',').trim()
            return if (correction.length > 3 && kind(correction) != null) goal(correction, previous.selected)
                else askGoal(previous.selected)
        }
        if (forms.any { it in setOf("поправить", "заново", "изменить", "переиначить") } && words.size <= 4)
            return askGoal(previous.selected)
        if (previous.goal.isEmpty()) return goal(phrase, previous.selected)
        if (previous.numbers == null) {
            val type = kind(phrase)
            if (type != null) return ask(previous.copy(numbers = type))
        } else {
            val answer = if (previous.numbers) number(folded)
                else stringAnswer(text)
            if (answer != null) {
                val shown = previous.example ?: return ask(previous.copy(
                    example = if (previous.numbers) "3 → $answer" else "« Ёж » → $answer"))
                val control = if (previous.numbers) "-7 → $answer" else "« ЛЁН » → $answer"
                val task = "${previous.goal}\nПримеры: $shown\nКонтроль: $control"
                if (!ForgeRepair.validTask(task) || TaskExamples.parse(task)?.controlCount != 1)
                    return Reply("Не удалось записать примеры. Попробуем описать задачу короче?")
                clear()
                return Reply("Проверю оба примера. Для запуска нужно отдельное подтверждение.", task, previous.selected)
            }
        }
        clear()
        return null
    }

    private fun number(text: String): String? {
        val raw = text.replace('−', '-').replace(Regex("""минус\s+"""), "-")
        val match = Regex("""(?:(?:будет|получится|это|должно|получиться|выйдет|значит|ну|ответ)[ ,]+)*(-?\d+)""")
            .matchEntire(raw) ?: return null
        return match.groupValues[1].toIntOrNull()?.toString()
    }

    private fun stringAnswer(raw: String): String? {
        val value = raw.trim()
        val inner = when {
            value.startsWith('«') && value.endsWith('»') -> value.drop(1).dropLast(1)
            value.length >= 2 && value.startsWith('"') && value.endsWith('"') -> value.drop(1).dropLast(1)
            value.equals("пустая строка", true) -> ""
            value.isNotEmpty() && value.all(Char::isLetter) -> value
            else -> return null
        }
        if (inner.length > 80 || inner.any { it in "«»\\\r\n" }) return null
        return "«$inner»"
    }

    private fun kind(text: String): Boolean? {
        val forms = Regex("""\p{L}+""").findAll(TextFold.fold(text)).take(24).map { it.value }.toList()
        val semantic = SemanticFeatures.available()
        val words = semantic?.words(forms).orEmpty()
        val lemmas = forms.flatMap { listOf(it) + LemmaHolder.loaded?.lemmas(it).orEmpty() }.toSet()
        fun topic(concepts: List<String>, stems: List<String>): Boolean {
            if (lemmas.any { word -> word in concepts || stems.any { word.startsWith(it) } }) return true
            val goals = semantic?.words(concepts) ?: return false
            // Порог темы из ChatTaskPlan. При пересечении спрашиваем, какая нужна проверка.
            return words.any { it.noun && semantic.matches(it, goals, 0.60) }
        }
        val integer = topic(listOf("число", "целое", "цифра"), listOf("числ", "удво", "удваива"))
        val string = topic(listOf("строка", "текст", "слово", "буква"), listOf("строк", "текст", "букв", "пробел", "регистр"))
        return integer.takeIf { integer != string }
    }
}
