package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Прибор «трек» ([Tracks]): теги обгоняют коллекцию, безымянный отпечаток
 * находится по порогу, пустой вход честно молчит.
 */
class TracksTest {

    private fun tags(artist: String? = null, title: String? = null) =
        Tags.TrackTags(artist, title, null, 12.3, Tags.Codec.OPUS)

    @Test
    fun `теги с именем — опознано по тегам, коллекция не спрашивается`() {
        val c = Tracks.Collection()
        c.remember(1, Tracks.Track("Пикник — Иероглиф", source = Tracks.Source.TAGS), "1,2,3,4")
        val r = Tracks.resolve(tags("Пикник", "Иероглиф"), "9,9,9", c)
        val found = r as Tracks.Result.Found
        assertEquals(Tracks.Source.TAGS, found.track.source)
        assertEquals("Пикник — Иероглиф", found.track.name)
        assertTrue(Tracks.line(r, 4).contains("опознал по тегам"))
    }

    @Test
    fun `тегов нет — отпечаток ищется в коллекции`() {
        val c = Tracks.Collection()
        val fp = (0 until 64).joinToString(",") { (it * 5 % 48).toString() }
        c.remember(7, Tracks.Track("Сохранённый трек", source = Tracks.Source.LIBRARY), fp)
        val r = Tracks.resolve(tags(), fp, c)
        val found = r as Tracks.Result.Found
        assertEquals(Tracks.Source.LIBRARY, found.track.source)
        assertEquals("Сохранённый трек", found.track.name)
        assertTrue(found.track.overlap!! >= Fingerprint.SAME)
        assertTrue(Tracks.line(r, 2).contains("узнал в коллекции"))
    }

    @Test
    fun `не нашлось — причина в строке, не сбой`() {
        val c = Tracks.Collection()
        val r = Tracks.resolve(tags(), "1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20", c)
        assertTrue(r is Tracks.Result.Unnamed)
        assertTrue(Tracks.line(r, 1).contains("не опознан: тегов нет"))
    }

    @Test
    fun `теги есть но пустые и отпечатка нет — считать нечем`() {
        val r = Tracks.resolve(tags("  ", ""), null, Tracks.Collection())
        assertEquals(Tracks.Result.NoMeans, r)
        assertTrue(Tracks.line(r, 1).contains("отпечаток короче нормы"))
    }

    @Test
    fun `короткий отпечаток не пишется в коллекцию`() {
        val c = Tracks.Collection()
        c.remember(1, Tracks.Track("мало", source = Tracks.Source.LIBRARY), "")
        assertEquals(0, c.size)
        assertNull(c.match(""))
    }
}
