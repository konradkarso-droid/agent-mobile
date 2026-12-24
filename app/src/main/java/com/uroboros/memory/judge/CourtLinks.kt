package com.uroboros.memory.judge

import com.uroboros.memory.nav.LemmaDictionary

/**
 * Только явно указанные следствия. Из наличия двух предметов следует
 * наличие каждого, но отсутствие одного предмета не отрицает второй.
 * Не переносим свойства группы на человека и не восстанавливаем
 * пропущенного участника по соседней фразе.
 */
internal class CourtLinks(private val words: LemmaDictionary) {
    private enum class Kind { HAS, NONE, NEVER, HELD, CANCELLED }
    private data class Fact(val scope: String, val kind: Kind, val objects: Set<String>)
    private val cache = mutableMapOf<List<String>, Fact?>()
    private fun read(t: List<String>): Fact? {
        if (t !in cache) cache[t] = parse(t)
        return cache[t]
    }

    fun compare(x: List<String>, y: List<String>): CourtPhrases.Contrast? {
        val a = read(x) ?: return null
        val b = read(y) ?: return null
        if (a.scope != b.scope) return null
        val common = a.objects.intersect(b.objects).singleOrNull() ?: return null
        val (positive, negative) = if (a.kind == Kind.HAS || a.kind == Kind.HELD) a.kind to b.kind
            else b.kind to a.kind
        if (!((positive == Kind.HAS && negative in listOf(Kind.NONE, Kind.NEVER)) ||
                (positive == Kind.HELD && negative == Kind.CANCELLED))) return null
        return CourtPhrases.Contrast("следствие-1/${a.scope}/$common/$positive/$negative") { t ->
            val f = read(t)
            if (f == null || f.scope != a.scope || common !in f.objects) null else when (f.kind) {
                positive -> CourtPhrases.Value.SECOND
                negative -> CourtPhrases.Value.FIRST
                else -> CourtPhrases.Value.OTHER
            }
        }
    }

    private fun noun(s: String) = words.analyze(s).filter {
        it.partOfSpeech == "NOUN" && it.tags.none { tag -> tag in names }
    }.map { it.lemma }.distinct().singleOrNull()

    private fun parse(t: List<String>): Fact? {
        if (t.size !in 2..7) return null
        if (t.size <= 3) {
            val event = noun(t[0])?.takeIf { it in events } ?: return null
            val result = when {
                t.size == 2 && t[1] == "отменили" -> Kind.CANCELLED
                t.size == 2 && t[1] in held -> Kind.HELD
                t.size == 3 && t[1] in held && t[2] in outcomes -> Kind.HELD
                else -> return null
            }
            return Fact("событие", result, setOf(event))
        }
        // Граница места задана явно. «Этот лес», «другой лес» и просто
        // «лес» без ссылки на исходное сообщение не отождествляем.
        val front = t[0] == "у" || t[0] == "в"
        val pos = if (front) 0 else 1
        val scope = when (t[pos]) {
            "у" -> if (t[pos + 1] in owners) "у/${t[pos + 1]}" else return null
            "в" -> if (noun(t[pos + 1]) != null) "в/${t[pos + 1]}" else return null
            else -> return null
        }
        fun one(word: String, kind: Kind): Fact? = noun(word)?.let { Fact(scope, kind, setOf(it)) }
        if (!front) return if (t.size == 4 && t.last() == "нет") one(t.first(), Kind.NONE) else null
        return when {
            t.size == 4 && t[2] == "нет" -> one(t[3], Kind.NONE)
            t.size == 4 && t[3] == "нет" -> one(t[2], Kind.NONE)
            t.size == 6 && t.subList(2, 5) == listOf("никогда", "не", "было") -> one(t[5], Kind.NEVER)
            t[2] != "есть" -> null
            t.size == 4 -> one(t[3], Kind.HAS)
            t.size == 7 && t[4] == "по" && t[5] == "кличке" && t[6].matches(nickname) &&
                t[6] !in excluded -> one(t[3], Kind.HAS)
            t.size == 6 && t[4] == "и" -> {
                val left = noun(t[3]) ?: return null
                val right = noun(t[5]) ?: return null
                Fact(scope, Kind.HAS, setOf(left, right))
            }
            else -> null
        }
    }

    companion object {
        private val names = setOf("Name", "Surn", "Geox", "Patr")
        private val events = setOf("тренировка", "встреча", "лекция", "занятие", "концерт", "поездка",
            "репетиция", "турнир", "совещание", "экскурсия", "урок", "собрание", "матч", "выставка")
        private val held = setOf("прошла", "прошел", "прошло", "состоялась", "состоялся", "состоялось")
        private val outcomes = setOf("хорошо", "успешно", "плохо", "отлично", "нормально")
        private val owners = setOf("меня", "тебя")
        private val nickname = Regex("[а-я]{2,32}")
        private val excluded = setOf("нет", "не", "или", "если", "наверное", "возможно")
    }
}
