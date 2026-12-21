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
        return Reply(if (selected == null) "Что должна делать функция? Опиши своими словами. Можно сказать «отмена»."
            else "Что должна делать исправленная функция? Опиши своими словами. Работаю с копией. Можно сказать «отмена».")
    }

    private fun ask(next: Draft): Reply {
        draft = next
        val numbers = next.numbers
        val question = when {
            numbers == null -> "С чем работает функция — с числом или с текстом?"
            next.example == null -> if (numbers) "Какой результат нужен для числа 3? Напиши только число."
                else "Что должно получиться из « Ёж »? По краям есть пробелы. Напиши одно слово. Чтобы сохранить пробелы, заключи ответ в «…»."
            else -> "Вот как я понял задачу.\n${next.goal}\n${next.example}\n" +
                "Проверим на другом примере. Ответ не передам модели. " +
                if (numbers) "Что должно получиться для −7? Напиши только число."
                else "Что должно получиться из « ЛЁН »? Напиши одно слово. Чтобы сохранить пробелы, заключи ответ в «…»."
        }
        return Reply("$question\nМожно ответить «поправить» или «отмена».")
    }

    private fun goal(text: String, selected: String?): Reply {
        if (!ForgeRepair.validTask(text)) return Reply("Слишком длинная задача. Опиши её короче.")
        // Готовую ручную постановку по-прежнему проверит ForgeAdmission.
        if (TaskExamples.marked(text)) {
            clear()
            return Reply("Проверю указанные примеры перед подтверждением.", text, selected)
        }
        val numbers = kind(text)
        val folded = TextFold.fold(text)
        val words = Regex("""\p{L}+""").findAll(folded).map { it.value }.toList()
        val proposed = when {
            // Отрицание и составное условие требуют ответа автора.
            words.any { it in setOf("не", "кроме", "если", "затем", "но", "и", "без") } -> null
            numbers == true && words.any { it.startsWith("удво") || it.startsWith("удваива") } -> "3 → 6"
            numbers == true && "модуль" in words -> "3 → 3"
            numbers == false && "нижн" in folded && "регистр" in folded -> "« Ёж » → « ёж »"
            numbers == false && "верхн" in folded && "регистр" in folded -> "« Ёж » → « ЁЖ »"
            numbers == false && "пробел" in folded && "кра" in folded -> "« Ёж » → «Ёж»"
            else -> null
        }
        return ask(Draft(text, selected, numbers, proposed))
    }

    /** Начало уже распознано ChatTaskPlan. Постороннюю реплику возвращаем обычному чату. */
    fun receive(text: String, build: Boolean): Reply? {
        val phrase = text.trim()
        val previous = draft
        if (build) return goal(phrase, previous?.takeIf { it.goal.isEmpty() }?.selected)
        if (previous == null) return null
        val folded = TextFold.fold(phrase).trimEnd('.', '!')
        when (folded) {
            "отмена", "отмени", "не надо", "стоп" -> {
                clear()
                return Reply("Отменил постановку. Сборку не запускал.")
            }
            "поправить", "заново", "изменить" -> return askGoal(previous.selected)
            "да", "нет" -> return Reply("Сборку не запускал. Нужен пример или отмена.")
        }
        if (previous.goal.isEmpty()) return goal(phrase, previous.selected)
        if (previous.numbers == null) {
            val type = kind(phrase)
            if (type != null) return ask(previous.copy(numbers = type))
        } else {
            val answer = if (previous.numbers) phrase.replace('−', '-').toIntOrNull()?.toString()
                else stringAnswer(text)
            if (answer != null) {
                val shown = previous.example ?: return ask(previous.copy(
                    example = if (previous.numbers) "3 → $answer" else "« Ёж » → $answer"))
                val control = if (previous.numbers) "-7 → $answer" else "« ЛЁН » → $answer"
                val task = "${previous.goal}\nПримеры: $shown\nКонтроль: $control"
                if (!ForgeRepair.validTask(task) || TaskExamples.parse(task)?.controlCount != 1)
                    return Reply("Не удалось записать примеры. Скажи «поправить» и опиши задачу короче или «отмена».")
                clear()
                return Reply("Проверю оба примера. Для запуска нужно отдельное подтверждение.", task, previous.selected)
            }
        }
        clear()
        return null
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
