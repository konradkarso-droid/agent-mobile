package com.uroboros.llm

import com.uroboros.util.TextFold
import java.io.DataInputStream
import java.io.InputStream

/**
 * Детектор порчи слов в ответе модели.
 *
 * ЧТО СЧИТАЕТСЯ ПОРЧЕЙ. Несуществующее слово, которым модель обходит запрет на
 * повтор: «людьмами», «воспаминания», «быстрогоwipeания», «процессов新陈代谢а».
 * Такая копия опасна вдвойне: прибор эха ([EchoCheck]) её уже не узнаёт, а в
 * ленте она становится образцом и размножается.
 *
 * ДВА СЛОЯ.
 *  1) Трафарет. В слове есть сочетание из 6 знаков подряд (с началом «^» и
 *     концом «$» слова), которого нет ни в одной словоформе словаря. Не
 *     проверяются: слова короче 4 букв (сочетания из 6 знаков в них нет), слова
 *     целиком заглавными (сокращения: «РОЯЗГСФ»), слова, стоящие в запросе в
 *     ТОЧНО той же форме (имена: «Уроборос», «Одмин») или в ней же с падежным
 *     окончанием («Праксом» при «Пракс» в запросе). Сверка с запросом по
 *     основе не годится: «людьмами» спряталось бы за «людьми» из прошлого
 *     ответа — а это и есть главная порча.
 *  2) Буквы. Латиница или иероглиф вплотную к русской букве; заглавная посреди
 *     русского слова («навЫков»). В русском ответе — латинское слово от 3 букв вне кавычек и
 *     скобок, которого нет в запросе. Иероглифы и латиница в кавычках или
 *     скобках — не порча: это перевод или термин, а китайский агенту разрешён,
 *     перевод даётся в скобках. Латинское слово из запроса — тоже не порча:
 *     агент переписывает то, что ему показали (имя модели с доски приборов:
 *     «qwen2.5-3b-instruct»). Сверка — без учёта заглавных, по тому же правилу
 *     «то же слово целиком», что и для русских слов.
 *
 * ЧЕГО НЕ УМЕЕТ.
 *  - Слово, все кусочки которого бывают в настоящих словах («отвечением»),
 *    пропускает.
 *  - Ошибку формы из настоящих слов («в моей памятей», «управление людям») не
 *    видит: это не порча, и прибор эха такую копию узнаёт сам — он сравнивает
 *    основы.
 *  - Новых слов, которых нет ни в словаре, ни в запросе («нейросеть», «промпт»),
 *    не знает — считает порчей.
 *  - Латинское слово, о котором просили, но которого в запросе нет («Как будет
 *    «красный» по-английски?» → «Red» без кавычек), считает порчей. Иероглиф после пробела или запятой («Хорошо,谢谢») — не считает.
 *  Отсюда ложные отказы — в разговорах о чужих языках и новых словах.
 *
 * ЧИСЛА И ИХ ОБЛАСТЬ. Модель Qwen2.5-3B, русская речь агента: на ответах с
 * DRY порчу ловит почти всю, на речи без DRY ложные отказы — единицы на сотни
 * ответов, все из перечисленных выше случаев. Перепроверяется прогоном
 * [check] по выгрузке журнала с телефона и ручным просмотром отмеченного.
 *
 * Трафарет — `app/src/main/assets/word_stencil6.bin`, формат и источник —
 * рядом, в `word_stencil6_SOURCE.md`. В памяти трафарет лежит сжатым так же,
 * как в файле ([Packed]), — около 2 МБ; распакованный, он занимал бы около 7.
 *
 * ВТОРОЙ ПОТРЕБИТЕЛЬ — определитель лица (memory.nav.PersonForm.words) через
 * [looksLikeWord]: отличить незнакомое слово от знакомого. Чего трафарет при
 * этом не умеет — то же, что выше: слово из настоящих кусочков он считает
 * настоящим, новое слово — незнакомым.
 */
class WordDamage private constructor(private val codes: Packed) {

    /** Сочетаний в трафарете. */
    val size: Int get() = codes.size

    /**
     * Сочетания по возрастанию, сжатые блоками по [BLOCK]: первое число блока
     * лежит целиком ([heads]), остальные — разностями с предыдущим, varint, в
     * общем массиве байт ([data]) с началом блока в [offsets]. Поиск — двоичный
     * по первым числам блоков, затем распаковка одного блока.
     *
     * Ответ тот же, что у поиска в распакованном массиве; платится распаковкой
     * до [BLOCK] разностей на сочетание — доли миллисекунды на слово.
     */
    private class Packed(val size: Int, val heads: LongArray, val offsets: IntArray, val data: ByteArray) {
        fun contains(code: Long): Boolean {
            val at = heads.binarySearch(code)
            if (at >= 0) return true
            val block = -at - 2
            if (block < 0) return false
            var v = heads[block]
            var p = offsets[block]
            val end = if (block + 1 < offsets.size) offsets[block + 1] else data.size
            while (p < end) {
                var delta = 0L
                var shift = 0
                while (true) {
                    val b = data[p++].toInt()
                    delta = delta or ((b and 0x7f).toLong() shl shift)
                    if (b and 0x80 == 0) break
                    shift += 7
                }
                v += delta
                if (v == code) return true
                if (v > code) return false
            }
            return false
        }
    }

    /** Сборка [Packed] по одному сочетанию, по возрастанию. */
    private class PackedBuilder(private val size: Int) {
        private val heads = LongArray((size + BLOCK - 1) / BLOCK)
        private val offsets = IntArray(heads.size)
        private var data = ByteArray(size + 16)
        private var len = 0
        private var count = 0
        private var prev = 0L

        fun add(code: Long) {
            if (count % BLOCK == 0) {
                heads[count / BLOCK] = code
                offsets[count / BLOCK] = len
            } else {
                var d = code - prev
                while (true) {
                    if (len + 1 > data.size) data = data.copyOf(data.size * 2)
                    val low = (d and 0x7f).toInt()
                    d = d ushr 7
                    if (d == 0L) { data[len++] = low.toByte(); break }
                    data[len++] = (low or 0x80).toByte()
                }
            }
            prev = code
            count++
        }

        fun build(): Packed {
            kotlin.check(count == size) { "сочетаний $count, ожидалось $size" }
            return Packed(size, heads, offsets, data.copyOf(len))
        }
    }

    /**
     * Найденные испорченные куски — как их показать человеку; пустой список —
     * порчи нет. [request] — слова запроса из [requestWords]: слово ответа,
     * стоящее там в той же форме, трафаретом не проверяется.
     */
    fun check(answer: String, request: Set<String>, english: Boolean = false): List<String> =
        inspect(answer, request, english, emptySet())

    /** Только реплики. Проверяем точную форму отдельно от слов запроса.
     * Склейку букв и чужой алфавит по-прежнему проверяем по исходному ответу. */
    internal fun checkReply(answer: String, request: Set<String>, english: Boolean): List<String> =
        inspect(answer, request, english, REPLY_TERMS)

    private fun inspect(answer: String, request: Set<String>, english: Boolean, terms: Set<String>): List<String> {
        val found = ArrayList<String>()
        val caps = CAPS.findAll(answer).mapTo(HashSet()) { TextFold.fold(it.value) }
        for (m in WORD.findAll(TextFold.fold(answer))) {
            val w = m.value
            if (w in caps || w in request || inflectedFrom(w, request)) continue
            if (!fits(w) && w !in terms) found += w
        }
        GLUED.find(answer)?.let { found += it.value }
        // Английские слова закономерно новые. Склейку алфавитов проверяем в обоих режимах.
        if (!english) LATIN.findAll(QUOTED.replace(answer, " "))
            .firstOrNull { it.value.lowercase() !in request }
            ?.let { found += it.value }
        return found
    }

    /**
     * Единственная ошибочная буква внутри русского слова в обычной прозе.
     * Для восстановления нужны и трафарет, и точное слово из текущей реплики.
     * Не меняем имена с заглавной, адреса, код, цитаты или несколько мест сразу.
     * Годность целого ответа затем проверяет лестница.
     */
    internal fun restoreLetter(answer: String, current: String): String? {
        if (!PLAIN.matches(current) || !PROSE.matches(answer) ||
            JOINED.containsMatchIn(current) || JOINED.containsMatchIn(answer)) return null
        val error = ONE_LETTER.findAll(answer).singleOrNull() ?: return null
        val wrong = error.value
        val position = wrong.indexOfFirst { it !in 'а'..'я' && it != 'ё' }
        val letter = wrong[position]
        val replacement = when (letter) {
            in 'А'..'Я', 'Ё' -> letter.lowercaseChar()
            else -> "асеорху"[LOOKALIKES.indexOf(letter).takeIf { it >= 0 } ?: return null]
        }
        val restored = wrong.replaceRange(position, position + 1, replacement.toString())
        if (restored.length < 5 || !looksLikeWord(restored)) return null
        if (AUTHOR_WORD.findAll(current).none { it.value == restored }) return null
        return answer.replaceRange(error.range, restored).takeIf(PLAIN::matches)
    }

    /** Готовая речь вне лестницы ответа, например пересказ статьи. */
    fun checkedProse(answer: String, request: String, english: Boolean = false): String? =
        answer.takeIf { it.isNotBlank() && (!english || !ReplyLanguage.wrongLanguage(it)) && check(it, requestWords(request), english).isEmpty() }

    /**
     * Слово запроса с падежным окончанием: «Пракс» → «Праксом», «Уроборос» →
     * «уроборосов». Имени нет в словаре, и его формы, которых нет в запросе
     * дословно, трафарет считал бы порчей. Основа — слово запроса целиком, не
     * короче 4 букв; окончание — из [CASE_ENDINGS]. Глагольные хвосты («-ся»)
     * сюда не входят: «обижуся» остаётся порчей.
     */
    private fun inflectedFrom(w: String, request: Set<String>): Boolean =
        (1..3).any { k ->
            w.length - k >= 4 && w.takeLast(k) in CASE_ENDINGS && w.dropLast(k) in request
        }

    /**
     * Похоже ли слово на настоящую русскую словоформу: все его сочетания есть в
     * трафарете. Любой регистр и «ё»; слово не из одних русских букв — не
     * похоже. Слова короче 4 букв трафарет не различает (см. шапку) — для них
     * ответ «похоже» ничего не значит.
     */
    fun looksLikeWord(word: String): Boolean {
        val w = TextFold.fold(word)
        return w.matches(WORD) && fits(w)
    }

    /** Все ли сочетания слова есть в трафарете. Слово — только буквы а–я. */
    private fun fits(word: String): Boolean {
        val s = "^" + word + "$"
        for (i in 0..s.length - N) {
            if (!codes.contains(pack(s, i))) return false
        }
        return true
    }

    /**
     * Проверка на заведомо испорченном и заведомо настоящем слове. Ложь — трафарет
     * прочитан неверно (пустой, не тот файл): детектор молчал бы на всём, и
     * молчание было бы неотличимо от «порчи нет».
     */
    fun selfCheck(): Boolean =
        check("людьмами", emptySet()).isNotEmpty() && check("людьми", emptySet()).isEmpty()

    companion object {
        /** Длина сочетания в знаках вместе с «^» и «$». */
        const val N = 6

        /**
         * Сочетаний в блоке сжатого трафарета ([Packed]). Объявленное число, не
         * подобранное: чем больше, тем меньше памяти на первые числа блоков и
         * тем дольше распаковка блока при поиске; 64 — около 110 КБ на первые
         * числа при 900 тысячах сочетаний.
         */
        const val BLOCK = 64

        // Берём только явно проверенные формы. Повтор моделью нового слова не подтверждает его.
        private val REPLY_TERMS = setOf(
            "конфиг", "конфига", "конфигу", "конфигом", "конфиге",
            "конфиги", "конфигов", "конфигам", "конфигами", "конфигах",
            "промпт", "промпта", "промпту", "промптом", "промпте",
            "промпты", "промптов", "промптам", "промптами", "промптах",
            "нейросеть", "нейросети", "нейросетью", "нейросетей", "нейросетям", "нейросетями", "нейросетях",
            "системник", "системника", "системнику", "системником", "системнике",
            "системники", "системников", "системникам", "системниками", "системниках",
        )
        private val WORD = Regex("[а-я]+")
        private val PLAIN = Regex("[а-яёА-ЯЁ ,.?!]+")
        private val PROSE = Regex("[а-яёА-ЯЁa-z ,.?!]+")
        private val JOINED = Regex("[а-яёА-ЯЁa-z][.][а-яёА-ЯЁa-z]")
        private val AUTHOR_WORD = Regex("[а-яёА-ЯЁ]+")
        private const val LOOKALIKES = "aceopxy"
        private val ONE_LETTER = Regex("(?<![а-яёА-ЯЁa-z])[а-яё]+[А-ЯЁ$LOOKALIKES][а-яё]+(?![а-яёА-ЯЁa-z])")
        private val CAPS = Regex("(?<![\\p{L}\\p{N}_])[А-ЯЁ]{2,}(?![\\p{L}\\p{N}_])")
        private val GLUED = Regex(
            "\\S*(?:[а-яёА-ЯЁ][a-zA-Z]|[a-zA-Z][а-яёА-ЯЁ]|[а-яё][А-ЯЁ]|" +
                "[а-яё][\\u4e00-\\u9fff]|[\\u4e00-\\u9fff][а-яё])\\S*"
        )
        /** Падежные окончания имён и существительных — объявленный список (см. inflectedFrom). */
        private val CASE_ENDINGS = setOf(
            "а", "я", "у", "ю", "е", "ы", "и", "ом", "ем", "ой", "ей", "ою", "ов", "ев", "ам", "ям", "ами", "ями", "ах", "ях",
        )
        private val QUOTED = Regex("«[^»]*»|\"[^\"]*\"|“[^”]*”|\\([^)]*\\)")
        private val LATIN = Regex("(?<![\\p{L}\\p{N}_])[a-zA-Z]{3,}(?![\\p{L}\\p{N}_])")
        private val MAGIC = byteArrayOf('U'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte(), '6'.code.toByte())

        /**
         * Слова запроса в том виде, в каком [check] сверяет с ними слова ответа:
         * русские — приведённые [TextFold], латинские — строчными. Латинские
         * выбираются тем же правилом, что ловит их в ответе, поэтому кусок
         * служебной разметки («tool» в «<tool_call>») сюда не попадает и
         * отдельно стоящее «tool» в ответе по-прежнему порча.
         */
        fun requestWords(text: String): Set<String> {
            val words = WORD.findAll(TextFold.fold(text)).mapTo(HashSet()) { it.value }
            LATIN.findAll(text).mapTo(words) { it.value.lowercase() }
            return words
        }

        /** Знак сочетания — 6 бит: «^» 0, «$» 1, а..я 2..33. */
        private fun code(c: Char): Long = when (c) {
            '^' -> 0L
            '$' -> 1L
            else -> (c - 'а' + 2).toLong()
        }

        private fun pack(s: String, from: Int): Long {
            var v = 0L
            for (j in 0 until N) v = (v shl 6) or code(s[from + j])
            return v
        }

        /**
         * Читает трафарет: «UST6», число сочетаний (4 байта, старший вперёд), затем
         * разности соседних сочетаний по возрастанию, каждая — varint (по 7 бит,
         * младшие вперёд). Файл не тот или обрезан — исключение с причиной.
         */
        fun read(input: InputStream): WordDamage {
            val d = DataInputStream(input.buffered())
            val magic = ByteArray(4)
            d.readFully(magic)
            kotlin.check(magic.contentEquals(MAGIC)) { "не файл трафарета" }
            val n = d.readInt()
            kotlin.check(n > 0) { "трафарет пуст" }
            val codes = PackedBuilder(n)
            var prev = 0L
            for (i in 0 until n) {
                var delta = 0L
                var shift = 0
                while (true) {
                    val b = d.read()
                    kotlin.check(b >= 0) { "трафарет обрезан на сочетании $i из $n" }
                    delta = delta or ((b and 0x7f).toLong() shl shift)
                    if (b and 0x80 == 0) break
                    shift += 7
                }
                kotlin.check(i == 0 || delta > 0) { "сочетания не по возрастанию" }
                prev += delta
                codes.add(prev)
            }
            return WordDamage(codes.build())
        }

        /** Трафарет из списка словоформ — для тестов и сверки; формы вне а–я (после приведения) пропускаются. */
        fun fromWords(words: Iterable<String>): WordDamage {
            val set = HashSet<Long>()
            for (raw in words) {
                val w = TextFold.fold(raw)
                if (!w.matches(WORD)) continue
                val s = "^" + w + "$"
                for (i in 0..s.length - N) set += pack(s, i)
            }
            val sorted = set.toLongArray().also { it.sort() }
            val codes = PackedBuilder(sorted.size)
            sorted.forEach(codes::add)
            return WordDamage(codes.build())
        }
    }
}

/**
 * Детектор порчи на всё время жизни процесса. Загружается один раз, не в
 * главном потоке ([load] вызывает экран при создании).
 *
 * Не загружен или не прошёл самопроверку — [damage] null, и тот, кто его
 * спрашивает, работает как без детектора; [meterLine] говорит об этом в
 * «Подробно», чтобы «порчи нет» не путалось с «детектор не работает».
 */
object WordDamageHolder {

    /** Трафарет детектора в app/src/main/assets — одно имя для экрана и службы. */
    const val ASSET = "word_stencil6.bin"

    sealed class State {
        object Loading : State()
        data class Failed(val reason: String) : State()
        data class Ready(val damage: WordDamage, val millis: Long) : State()
    }

    @Volatile
    var state: State = State.Loading
        private set

    private var started = false

    /** Детектор, если загружен и прошёл самопроверку; иначе null. */
    val damage: WordDamage? get() = (state as? State.Ready)?.damage

    fun meterLine(): String = when (val s = state) {
        State.Loading -> "Детектор порчи: загружается"
        is State.Failed -> "Детектор порчи НЕ РАБОТАЕТ: ${s.reason} — испорченные слова в ленту пропускаются"
        is State.Ready -> "Детектор порчи: сочетаний ${s.damage.size}, загружен за ${s.millis} мс" +
            " · по тому же трафарету незнакомое слово на -у/-ю в определителе лица — «не ясно»"
    }

    /**
     * Читает трафарет из [open]. Повторный вызов ничего не делает. Любая ошибка
     * (нет файла, обрезан, нехватка памяти) или проваленная самопроверка —
     * [State.Failed] с причиной.
     */
    @Synchronized
    fun load(open: () -> InputStream) {
        if (started) return
        started = true
        val t0 = System.nanoTime()
        state = try {
            val d = open().use { WordDamage.read(it) }
            if (d.selfCheck()) {
                // Тот же трафарет — определителю лица (memory.nav.PersonForm.words).
                com.uroboros.memory.nav.PersonForm.words = d
                State.Ready(d, (System.nanoTime() - t0) / 1_000_000)
            } else {
                State.Failed("самопроверка не прошла — файл трафарета не тот")
            }
        } catch (e: Throwable) {
            State.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
}

/**
 * Язык текущего автора. Историю, имена участников, память и материалы поиска
 * сюда не передаём. Адрес или пример программы сами по себе язык не задают.
 */
internal object ReplyLanguage {
    const val ENGLISH = "Reply in English to the current speaker."
    private val ignored = Regex(
        "(?is)\u0060\u0060\u0060.*?(?:\u0060\u0060\u0060|$)|\u0060[^\u0060]*\u0060|«[^»]*»|“[^”]*”|\"[^\"\\n]*\"|" +
            "(?m:^[ \\t]*>[^\\n]*)|(?:https?://|www\\.|@)\\S+|[\\w.-]+@[\\w.-]+"
    )
    // Обращение с запятой может быть на другом языке. Строка с сигнатурой
    // функции и телом, как и выделенный фрагмент кода, не является речью.
    private val address = Regex(
        """^\s*[А-ЯЁ][а-яё]+\s*,\s*|,\s*[А-ЯЁ][а-яё]+[!.?…]*\s*$"""
    )
    private val signature = Regex(
        """(?m)^[ \t]*(?:[\w.<>]+[ \t]+){1,6}\w+\([^()\n]*\)[ \t]*(?:[:={]|->)[^\n]*"""
    )
    private val russianFrame = setOf("объясни", "расскажи", "почему", "зачем", "что", "как", "переведи", "значит")
    private val token = Regex("[\\p{L}\\p{N}_]+")
    private val cues = setOf(
        "i", "you", "we", "he", "she", "they", "it", "your", "my", "me", "is", "are", "was",
        "can", "could", "do", "does", "did", "will", "would", "should", "what", "why", "how",
        "when", "where", "which", "who", "the", "a", "an", "and", "for", "to", "please", "tell",
        "help", "explain", "hi", "hey", "hello", "thanks", "thank", "yes", "no", "sure", "bye",
        "goodbye", "morning", "evening", "great", "fine", "okay", "sorry", "welcome", "awesome", "good"
    )

    fun english(text: String): Boolean {
        var latin = 0
        var russian = 0
        var cue = false
        val content = ignored.replace(text.take(4096), " ")
        val spoken = signature.replace(content, " ")
        if (token.find(spoken)?.value.orEmpty().lowercase() in russianFrame) return false
        val prose = address.replace(spoken, " ")
        for (m in token.findAll(prose)) {
            val w = m.value.lowercase()
            if (w in russianFrame && latin == 0) return false
            if (w.all { it in 'а'..'я' || it == 'ё' }) russian++
            if (w.all { it in 'a'..'z' }) {
                if (w in cues) cue = true
                latin++
            }
        }
        if (russian > 0) return cue && latin >= russian * 2 + 1
        if (prose.any { it in "{}=;" } && !prose.contains('?')) return false
        return cue || (latin >= 2 && prose.none { it in "()" })
    }

    /** Проверяем и при недоступном трафарете. Короткие числа, URL и код нейтральны. */
    fun wrongLanguage(answer: String): Boolean {
        val prose = address.replace(ignored.replace(answer.take(4096), " "), " ")
        val russian = prose.count { it in 'А'..'я' || it == 'ё' || it == 'Ё' }
        return russian >= 2 && russian > prose.count { it in 'A'..'Z' || it in 'a'..'z' }
    }

    /** Сообщение для экрана. Ни содержимое отказа, ни чужие черновики сюда не входят. */
    fun screenNotice(question: String, emptyEnd: GenerationEnd?): String {
        val en = english(question)
        return when (emptyEnd) {
            GenerationEnd.WATCHDOG_TIMEOUT -> if (en)
                "The time limit was reached before a reply appeared. You can resend the same message."
            else "Время на ответ истекло. Можно отправить то же сообщение ещё раз."
            GenerationEnd.WATCHDOG_CRITICAL -> if (en)
                "Device protection stopped the reply. Wait until the device returns to normal."
            else "Защита устройства остановила ответ. Дождись, пока устройство вернётся в норму."
            GenerationEnd.CANCELLED, GenerationEnd.STOPPED_BY_CALLER ->
                if (en) "Reply cancelled." else "Ответ отменён."
            GenerationEnd.ENGINE_ERROR ->
                if (en) "The model stopped with an error." else "При подготовке ответа произошла ошибка движка."
            null -> if (en) "I couldn't select a suitable reply." else "Не удалось выбрать подходящий ответ."
            else -> if (en) "The model returned no text." else "Модель не выдала текста."
        }
    }

    fun stub(text: String): String = if (english(text))
        "I can't give a clear answer right now. Could you rephrase that?" else ConversationJournal.STUB
}
