package com.uroboros.memory.nav

import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.Sticker

/**
 * Поправка о себе: собеседник сказал о себе то, что спорит с его же прежней
 * записью о себе, — прежняя замолкает. Чистая логика: решает, какие записи
 * сняты; снимает HourglassMemory (путь RejectPath.CORRECTED).
 *
 * ПОЧЕМУ БЕЗ КНОПКИ И БЕЗ СУДЬИ. О себе прав тот, о ком факт, и он уже решил —
 * сказав. «Я не работаю по субботам» после «Я работаю по субботам» — это не
 * спор двух источников, который надо рассудить, а перемена (или поправка) от
 * единственного, кто знает. Решает человек, словами; код только узнаёт, что
 * он это сделал. Поздняя фраза сильнее ранней.
 *
 * УСЛОВИЯ — все сразу ([superseded]):
 *  - обе записи — сказанное одним собеседником (Coordinates.speakerOf с
 *    ключом владельца): слова другого человека из канала не снимают записей
 *    владельца — до ключа говорящий обеих читался по `source`, чужая персона
 *    числилась владельцем, и единственное, что держало её за чужой голос,
 *    была подпись в тексте — случайная защита, а не граница;
 *  - обе — целиком его своя речь, без подписи, пересказа и цитаты
 *    (ForeignSpeech.allOwn): «Клод сказал, что я не программист» — заявка
 *    Клода, а не перемена от того, кто знает; вставленная реплика Клода с его
 *    «я» не снимается фразой владельца о себе;
 *  - обе — о нём самом ([aboutSelf]): есть первое лицо, нет обращения к
 *    агенту, не только вопросы и просьбы;
 *  - правило противоречия видит спор (RiskTrigger.contradicts: отрицание,
 *    другое число, «не Y, а Z», замена слова);
 *  - прежняя не скрыта и не отвергнута.
 *
 * ЧТО НЕ ПОДПАДАЕТ: факты о мире («Меркурий светит…») — там голос не у
 * собеседника, их рассуждает судья с человеком; слова агента; слова одного
 * собеседника о другом.
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - чужую речь узнаёт с промахами ForeignSpeech: своё, принятое за чужое,
 *    поправкой не считается — обе записи остаются, как без этого механизма;
 *  - поправку без отрицания и без числа («Теперь я в Самаре») правило не
 *    видит — обе записи остаются, как и без этого механизма;
 *  - ложный спор снимает верную запись: «Я не стоматолог, я просто был у
 *    стоматолога» снимет «Я был у стоматолога». Тот же факт обычно повторён в
 *    новой записи, поэтому вред мал;
 *  - снятая запись не возвращается сама: вернуть смысл можно только новой
 *    фразой, которая снимет поправку;
 *  - «о себе» — по форме (лицо), со всеми промахами PersonForm.
 */
object OwnCorrection {

    /** Запись — слова собеседника о себе (описание объекта, «УСЛОВИЯ»). */
    fun aboutSelf(text: String): Boolean {
        if (RiskTrigger.assertsNothing(text)) return false
        val form = PersonForm.of(text)
        return form.aboutSpeaker && !form.aboutAddressee
    }

    /**
     * Какие записи из [pool] снимает новая запись [candidate]. Пусто — нечего
     * снимать (в том числе когда кандидат не о себе).
     *
     * [ownerKey] — ключ владельца из канала (отметка «это я»): слова снимаются
     * только у того же говорящего, чей ключ совпал.
     */
    fun superseded(candidate: Sticker, pool: List<Sticker>, ownerKey: String? = null): List<Sticker> {
        val speaker = Coordinates.speakerOf(candidate, ownerKey) ?: return emptyList()
        if (!aboutSelf(candidate.content) || !ForeignSpeech.allOwn(candidate.content)) return emptyList()
        // Разбор чужой речи — последним: он дороже остальных проверок, а
        // доходят до него только пары, которые снялись бы.
        return pool.filter { old ->
            old.id != candidate.id &&
                Coordinates.speakerOf(old, ownerKey) == speaker &&
                !old.reviewPending && old.rejectedAt == null &&
                aboutSelf(old.content) &&
                RiskTrigger.contradicts(old.content, candidate.content) &&
                ForeignSpeech.allOwn(old.content)
        }
    }

    /** Строка прибора о последней поправке; [corrected] — тексты снятых записей. */
    fun meter(newText: String, corrected: List<String>): String =
        if (corrected.isEmpty()) "Поправка: последняя запись ничего не сняла"
        else "Поправка: «${short(newText)}» сняла " +
            corrected.joinToString(", ") { "«${short(it)}»" }

    private fun short(text: String): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= SHORT_CHARS) flat else flat.take(SHORT_CHARS).trimEnd() + "…"
    }

    /** Сколько знаков записи показывать в строке прибора. Объявленное число. */
    const val SHORT_CHARS = 60
}

/**
 * Наблюдение за явным выбором внутри одного окна. Принимаются только
 * обращения к агенту. Вызвавшая сторона отделяет разговор и ветку,
 * передаёт автора из канала и номер хода. Текст ответа не пополняет историю
 * решений. Этот разбор никогда не вызывает OwnCorrection.superseded.
 */
internal object ChoiceTrace {
    data class Line(val author: String, val text: String, val turn: Int)
    enum class Match { CURRENT, PREVIOUS, DIFFERENT, OPEN }
    enum class Support { PLAIN, REMIND, RETAIN, CONTEXT, TIGHT }
    data class Result(val match: Match, val basis: Int? = null)
    private data class Value(val field: String, val word: String)
    private val open = Result(Match.OPEN)

    // Закрытый словарь не позволяет принять произвольное соседнее слово
    // за значение поля. При расширении нужны встречные примеры.
    private val colours = mapOf(
        "синий" to "синий", "синим" to "синий", "синего" to "синий",
        "красный" to "красный", "красным" to "красный", "красного" to "красный",
        "белый" to "белый", "белым" to "белый", "белого" to "белый",
        "черный" to "черный", "черным" to "черный", "черного" to "черный",
        "зеленый" to "зеленый", "зеленым" to "зеленый", "зеленого" to "зеленый",
    )
    internal fun isColourLemma(word: String): Boolean = colours[word] == word

    private val fields = mapOf(
        "фон" to colours, "цвет" to colours,
        "режим" to listOf("онлайн", "офлайн").associateWith { it },
        "материал" to listOf("дуб", "бук", "ясень").associateWith { it },
        "формат" to listOf("текст", "список", "таблица").associateWith { it },
    )
    private val ask = Regex("""(?:скажи, |а |повтори, )?какой (фон|цвет|режим|материал|формат) (я выбрал[а]?|мы оставили|я просил[а]?|я заказал[а]?|теперь указать в задании)(?: в итоге)?\?(?: одно слово\.)?""")
    private val change = Regex("""^(?:(?:я )?передумал[а]?|поправка|меняю решение)[,:] +""")
    private val want = Regex("""^(?:теперь )?(?:(?:я |мне )?(?:хочу|выбираю|нужен|выбрал[а]?)|давай сделаем|выберем|вернем|оставляем|пусть) +""")
    private val instead = Regex("""вместо ([а-я]+) (фона|цвета) хочу ([а-я]+)""")
    private val reply = Regex("""^(?:вы выбрали|ты выбрал[а]?|вы просили|ты просил[а]?|выбран|выбрали) +""")
    private val spaces = Regex(" +")
    private fun fold(text: String) = com.uroboros.util.TextFold.fold(text.trim()).replace(spaces, " ")

    fun accepts(question: String): Boolean = question.length <= 120 && ask.matches(fold(question))

    private fun pair(text: String): Value? {
        val words = text.split(' ')
        val (field, raw) = when {
            words.size == 2 && words[0] in fields -> words[0] to words[1]
            words.size == 2 && words[1] in fields -> words[1] to words[0]
            words.size == 3 && words[1] in listOf("будет", "—") -> words[0] to words[2]
            else -> return null
        }
        return fields[field]?.get(raw)?.let { Value(field, it) }
    }

    /** null — вопрос вне поддерживаемой формы. OPEN — вопрос распознан,
     * но нет надёжного основания или однозначного ответа. Границы в 16
     * обращений и 360 знаков объявлены для дешёвой проверки на телефоне. */
    fun check(history: List<Line>, author: String, question: String, answer: String, group: Boolean): Result? {
        if (!accepts(question)) return null
        val selection = selection(history, author, question, group) ?: return open
        return selection.compare(answer)
    }

    /** Решение автора доступно до генерации. Ответы агента годятся только
     * для проверки и никогда не могут изменить сам выбор. */
    internal class Selection(val field: String, private val choices: List<Pair<Int, String>>) {
        val basis = choices.last().first
        fun compare(answer: String): Result {
            if (answer.length > 120) return open
            val said = reply.replaceFirst(fold(answer).removeSuffix("."), "")
            val value = fields.getValue(field)[said] ?: pair(said)?.takeIf { it.field == field }?.word ?: return open
            val match = when {
                value == choices.last().second -> Match.CURRENT
                choices.any { it.second == value } -> Match.PREVIOUS
                else -> Match.DIFFERENT
            }
            return Result(match, basis)
        }
    }

    internal fun fieldOf(question: String, group: Boolean): String? {
        if (question.length > 120) return null
        val q = ask.matchEntire(fold(question)) ?: return null
        if (group && !q.groupValues[2].startsWith("я ")) return null
        return q.groupValues[1]
    }

    internal fun selection(history: List<Line>, author: String, question: String, group: Boolean): Selection? {
        val field = fieldOf(question, group) ?: return null
        if (author.isBlank()) return null
        val mine = history.asReversed().asSequence().filter { it.author == author }.take(16).toList().asReversed()
        if (mine.any { it.turn < 0 } || mine.zipWithNext().any { (a, b) -> a.turn > b.turn }) return null
        val choices = mutableListOf<Pair<Int, String>>()
        for (line in mine) {
            if (line.text.length > 360 || !ForeignSpeech.allOwn(line.text)) return null
            val text = fold(line.text)
            if (text.startsWith("а можно ") && text.endsWith('?') &&
                pair(text.removePrefix("а можно ").dropLast(1)) != null) continue
            if (accepts(text)) continue
            val body = change.replaceFirst(text.removeSuffix("."), "")
            val seen = mutableSetOf<String>()
            for (part in body.split(". ", " и ")) {
                if (part.endsWith(" не меняй") && part.removeSuffix(" не меняй") in fields) continue
                val swap = instead.matchEntire(part)?.groupValues
                val choice = if (swap != null) {
                    if (swap[2].dropLast(1) != field || choices.isEmpty() ||
                        choices.last().second != colours[swap[1]]) return null
                    Value(field, colours[swap[3]] ?: return null)
                } else pair(want.replaceFirst(part, "")) ?: return null
                if (!seen.add(choice.field)) return null
                if (choice.field == field) choices += line.turn to choice.word
            }
        }
        return if (choices.isEmpty()) null else Selection(field, choices)
    }
}
