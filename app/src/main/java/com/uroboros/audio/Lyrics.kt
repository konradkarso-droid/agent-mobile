package com.uroboros.audio

import java.net.URLEncoder

/**
 * Прибор «текст трека»: слова песни по «исполнитель — название» из тегов.
 * Источник — LRCLIB: бесплатный, без ключа, ответ — плоский JSON с текстом
 * и синхронными метками. Чистая логика: адрес запроса, разбор ответа и
 * строка для ленты; сама сеть — платформенный шов [Http] (телефон — OkHttp
 * в audio/android, тесты и стенд — canned-ответы), тот же приём, что
 * [Heard.OpusDecoder] и [Engines.AsrEngine].
 *
 * ЗАЧЕМ. Слой «услышать и оценить»: у голосового слова читает whisper
 * (п. 5 плана), у трека имя дают теги, а СЛОВА песни — отдельный поход,
 * и он честно отделён от прибора «трек» (Tracks.KDoc: тексты — сетевой
 * потребитель находки, не сам прибор). Владелец в п. 6 плана решил: LRCLIB.
 *
 * КАК СПРАШИВАЕТСЯ. [ask] по исполнителю и названию; таймаут — объявленное
 * число: текст трека не дороже хода. Ответы три, и они разные: текст
 * найден, на сервере текста НЕТ (не то же, что «не достучались»), спросить
 * не вышло — с причиной. Разбор [of] — плоский JSON, поля строки; метки
 * синхронного текста [мм:сс.хх] снимаются, если плоского текста нет, —
 * «из синхронного» называется в строке, чтобы не выдавать снятые метки
 * за первоисточник.
 *
 * ЧЕГО ПРИБОР НЕ УМЕЕТ (границы, названные честно):
 *  - поиска по обрывку НЕТ: только точный вход «исполнитель + название»
 *    (endpoint /api/get); теги без одного из двух — не спрошено вовсе;
 *  - вложенные объекты JSON не разбирает: /api/get плоский — на этом
 *    стоит разбор; сменит API формат — прибор честно откажет строкой;
 *  - инструментальная запись отличается только молчанием полей — строка
 *    скажет «текста нет», не «инструментальная»: LRCLIB не отдаёт
 *    различимого признака в тексте, граница названа здесь;
 *  - переводов нет: текст на языке записи, какой отдал сервер.
 *
 * ГДЕ СВЕРЕНО: LyricsTest — canned-JSON со всеми полями, пустым текстом,
 * только синхронным (метки сняты), без полей, с переносами строк и
 * экранами в тексте; [ask] — на всех трёх ветках [Reply]. Живой прогон
 * LRCLIB — docs/checklist/TEKSTY_TREKOV_2026-12-13.md (тот же вход, что
 * у телефона, запросами стенда).
 */
object Lyrics {

    /** HTTP-шов: телефон даёт OkHttp, тесты и стенд — canned-ответы. */
    fun interface Http {
        fun get(url: String, timeoutMs: Int): Reply
    }

    /** Ответ шва: тело, «на сервере нет» или «не достучались» — словом, не кодом. */
    sealed class Reply {
        data class Body(val json: String) : Reply()
        object NotFound : Reply()
        data class Failed(val why: String) : Reply()
    }

    /** Итог: текст песни, «текста нет» или «не спросить» с причиной. */
    sealed class Found {
        data class Text(val words: Words) : Found()
        object Missing : Found()
        data class Refused(val why: String) : Found()
    }

    /** Слова песни: плоский текст и сколько непустых строк. */
    data class Words(
        val plain: String,
        val lines: Int,
        /** true — выведен из синхронного снятием меток [мм:сс.хх]. */
        val fromSynced: Boolean,
    )

    /** Таймаут запроса — объявленное число: текст трека не дороже хода. */
    const val TIMEOUT_MS = 8_000

    /** Спросить текст: вход — исполнитель и название, сеть — шов [Http]. */
    fun ask(artist: String, title: String, http: Http): Found =
        when (val r = http.get(requestUrl(artist, title), TIMEOUT_MS)) {
            is Reply.Body -> when (val w = of(r.json)) {
                null -> Found.Missing
                else -> Found.Text(w)
            }
            is Reply.NotFound -> Found.Missing
            is Reply.Failed -> Found.Refused(r.why)
        }

    /** Адрес запроса: кодирование — RFC 3986, кириллица и амперсанды — процентами. */
    fun requestUrl(artist: String, title: String): String =
        "https://lrclib.net/api/get?artist_name=" + enc(artist) + "&track_name=" + enc(title)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Разбор ответа LRCLIB. null — текста нет: полей нет, они пусты или
     * запись инструментальная. Синхронный без плоского — метки снимаются,
     * пустые после этого строки выкидываются, происхождение названо
     * ([Words.fromSynced]).
     */
    fun of(json: String): Words? {
        val plain = stringOf(json, "plainLyrics")?.trim()
        if (!plain.isNullOrEmpty()) return Words(plain, lines(plain), false)
        val synced = stringOf(json, "syncedLyrics")
            ?.replace(Regex("\\[[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?]"), "")
            ?.split('\n')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.joinToString("\n")
        if (synced.isNullOrEmpty()) return null
        return Words(synced, lines(synced), true)
    }

    /** Часть строки ленты о тексте: слова целиком — тихая обрезка была бы ложью. */
    fun line(f: Found): String = when (f) {
        is Found.Text -> "текст (LRCLIB" +
            (if (f.words.fromSynced) ", из синхронного" else "") +
            ", ${f.words.lines} ${строк(f.words.lines)}): «${f.words.plain}»"
        is Found.Missing -> "текста на LRCLIB нет"
        is Found.Refused -> "текст не спросить — ${f.why}"
    }

    /** Русская форма числа строк: строка / строки / строк. */
    private fun строк(n: Int) = when {
        n % 100 in 11..14 -> "строк"
        n % 10 == 1 -> "строка"
        n % 10 in 2..4 -> "строки"
        else -> "строк"
    }

    /** Непустые строки текста: пустые не считаются песней. */
    private fun lines(text: String) = text.split('\n').count { it.isNotBlank() }

    /**
     * Значение строкового поля плоского JSON; null — поля нет или значение
     * не строка (JSON null, число, логическое). Экраны — по JSON: «\n, \t,
     * \r, \b, \f, \/» и юникод-экран.
     */
    internal fun stringOf(json: String, key: String): String? {
        var at = json.indexOf("\"$key\"")
        while (at >= 0) {
            var i = at + key.length + 2
            while (i < json.length && json[i].isWhitespace()) i++
            if (i < json.length && json[i] == ':') {
                i++
                while (i < json.length && json[i].isWhitespace()) i++
                if (i < json.length && json[i] == '"') return readString(json, i)
                return null
            }
            at = json.indexOf("\"$key\"", at + 1)
        }
        return null
    }

    /** Строка JSON от открывающей кавычки; null — не закрылась или экран битый. */
    private fun readString(s: String, start: Int): String? {
        val out = StringBuilder()
        var i = start + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '"') return out.toString()
            if (c != '\\') {
                out.append(c)
                i++
                continue
            }
            if (i + 1 >= s.length) return null
            when (val e = s[i + 1]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'b' -> out.append('\b')
                'f' -> out.append('')
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                '/' -> out.append('/')
                'u' -> {
                    if (i + 5 >= s.length) return null
                    val code = s.substring(i + 2, i + 6).toIntOrNull(16) ?: return null
                    out.append(code.toChar())
                    i += 4
                }
                else -> return null
            }
            i += 2
        }
        return null
    }
}
