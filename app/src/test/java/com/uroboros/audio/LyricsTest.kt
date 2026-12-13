package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lyrics — прибор «текст трека» (LRCLIB). Где сверено: canned-JSON на все
 * ветки разбора (полный, только синхронный, пустые поля, юникод-экраны),
 * адрес запроса — с кириллицей и амперсандами, [ask] — на всех трёх
 * ответах шва. Живой прогон LRCLIB — docs/checklist/TEKSTY_TREKOV_
 * 2026-12-13.md.
 */
class LyricsTest {

    // ------------------------------------------------------------ адрес

    @Test
    fun `адрес - кириллица и пробелы процентами`() {
        assertEquals(
            "https://lrclib.net/api/get?artist_name=%D0%98%D1%80%D0%B8%D0%BD%D0%B0" +
                "+%D0%91%D0%BE%D0%B3%D1%83%D1%88%D0%B5%D0%B2%D1%81%D0%BA%D0%B0%D1%8F" +
                "&track_name=%D0%A7%D0%B5%D0%BC+%D1%82%D1%8B+%D0%B4%D1%8B%D1%88%D0%B8%D1%88%D1%8C",
            Lyrics.requestUrl("Ирина Богушевская", "Чем ты дышишь"),
        )
    }

    @Test
    fun `адрес - амперсанд в названии не рвёт запрос`() {
        val url = Lyrics.requestUrl("A & B", "Up&Down")
        assertTrue(url.endsWith("&track_name=Up%26Down"))
        assertTrue(url.contains("artist_name=A+%26+B"))
    }

    // ------------------------------------------------------------ разбор

    @Test
    fun `полный ответ - плоский текст, синхронный не трогается`() {
        val w = Lyrics.of(
            """{"id":1,"trackName":"Чем ты дышишь","artistName":"Ирина","duration":214,
            "instrumental":false,"plainLyrics":"первая\n\nвторая строка","syncedLyrics":"[00:01.00] первая"}""",
        )!!
        assertEquals("первая\n\nвторая строка", w.plain)
        assertEquals(2, w.lines)
        assertEquals(false, w.fromSynced)
    }

    @Test
    fun `только синхронный - метки сняты, происхождение названо`() {
        val w = Lyrics.of(
            """{"plainLyrics":null,"syncedLyrics":"[00:12.34] Куплет первый\n[00:15.20] Припев"}""",
        )!!
        assertEquals("Куплет первый\nПрипев", w.plain)
        assertEquals(2, w.lines)
        assertTrue(w.fromSynced)
        assertTrue(Lyrics.line(Lyrics.Found.Text(w)).contains("из синхронного"))
    }

    @Test
    fun `полей нет - текста нет, null`() {
        assertNull(Lyrics.of("""{"trackName":"x","instrumental":true}"""))
        assertNull(Lyrics.of("""{"plainLyrics":null,"syncedLyrics":null}"""))
        assertNull(Lyrics.of("{}"))
        assertNull(Lyrics.of("""{"plainLyrics":"   ","syncedLyrics":"[00:01.00] "}"""))
    }

    @Test
    fun `экраны JSON - переносы, кавычки, косая черта, юникод`() {
        // Последовательности экранов собраны конкатенацией, а не сырой
        // строкой: в сырой \/ и \x — незаконные экраны для Java-стаба kapt.
        val json = "{\"plainLyrics\":\"первая " +
            "\\\"цитата\\\"\\nслэш " + '\\' + "/ и " + '\\' + "u0410\"}"
        val w = Lyrics.of(json)!!
        assertEquals("первая \"цитата\"\nслэш / и А", w.plain)
        assertEquals(2, w.lines)
    }

    @Test
    fun `битая строка не закрывается - null, не догадка`() {
        val незакрытая = "{\"plainLyrics\":\"незакрытая"
        val битыйЭкран = "{\"plainLyrics\":\"плохой экран " + '\\' + "x\"}"
        assertNull(Lyrics.of(незакрытая))
        assertNull(Lyrics.of(битыйЭкран))
    }

    @Test
    fun `пустые строки текста не считаются песней`() {
        val w = Lyrics.of("""{"plainLyrics":"\n\nслова\n\n"}""")!!
        assertEquals(1, w.lines)
    }

    // ------------------------------------------------------------ спрос

    /** Шов-подмена: отвечает заготовленным, не выходя в сеть. */
    private fun http(reply: Lyrics.Reply) = Lyrics.Http { _, _ -> reply }

    @Test
    fun `спрос - тело ответа даёт текст`() {
        val f = Lyrics.ask("Ирина", "Чем ты дышишь", http(Lyrics.Reply.Body("""{"plainLyrics":"куплет"}""")))
        assertTrue(f is Lyrics.Found.Text)
        assertEquals("куплет", (f as Lyrics.Found.Text).words.plain)
    }

    @Test
    fun `спрос - 404 это «текста нет», не ошибка`() {
        assertEquals(Lyrics.Found.Missing, Lyrics.ask("А", "Б", http(Lyrics.Reply.NotFound)))
        assertEquals(Lyrics.Found.Missing, Lyrics.ask("А", "Б", http(Lyrics.Reply.Body("{}"))))
    }

    @Test
    fun `спрос - сеть не достучалась, причина названа`() {
        val f = Lyrics.ask("А", "Б", http(Lyrics.Reply.Failed("таймаут")))
        assertTrue(f is Lyrics.Found.Refused)
        assertTrue((f as Lyrics.Found.Refused).why.contains("таймаут"))
    }

    @Test
    fun `таймаут - объявленное число, не решение шва`() {
        var asked = 0
        val seam = Lyrics.Http { _, timeout -> asked = timeout; Lyrics.Reply.NotFound }
        Lyrics.ask("А", "Б", seam)
        assertEquals(Lyrics.TIMEOUT_MS, asked)
    }

    // ------------------------------------------------------------ строка

    @Test
    fun `строки ленты - все три исхода названы словами`() {
        val text = Lyrics.line(Lyrics.Found.Text(Lyrics.Words("куплет\nприпев", 2, false)))
        assertEquals("текст (LRCLIB, 2 строки): «куплет\nприпев»", text)
        assertEquals("текста на LRCLIB нет", Lyrics.line(Lyrics.Found.Missing))
        assertEquals("текст не спросить — сеть", Lyrics.line(Lyrics.Found.Refused("сеть")))
    }
}
