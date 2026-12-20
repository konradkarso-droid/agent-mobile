package com.uroboros.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Прибор «слух» ([AudioKind]) на синтетике, где состав известен: тишина,
 * слогоподобные всплески, ровные ноты, ноты с перепадом громкости, сплошной
 * шум. Черты тональности (33%) и пауз (2%) ЗАМЕРЕНЫ живым замером — 32 файла
 * владельца, матрица 32/32; черты тишины и гула — объявлены. Тест проверяет,
 * что правила решают известную синтетику, не что пороги «выглядят хорошо».
 */
class AudioKindTest {

    private val sr = 16000

    /** Слоги: шумовые всплески с тихими промежутками, как паузы между словами. */
    private fun syllables(sec: Double, loud: Double = 0.6, soft: Double = 0.06): DoubleArray {
        val rnd = Random(7)
        val samples = DoubleArray((sec * sr).toInt())
        var i = 0
        while (i < samples.size) {
            val amp = if ((i / sr.toInt()) % 2 == 0) loud else soft // чередование по полсекунды
            samples[i] = (rnd.nextDouble() * 2 - 1) * amp
            i++
        }
        return samples
    }

    /** Музыка: устойчивые двухголосные интервалы, смена каждые полсекунды. */
    private fun chords(sec: Double): DoubleArray {
        val out = DoubleArray((sec * sr).toInt())
        val seq = listOf(261.63 to 329.63, 392.0 to 493.88) // до+ми, соль+си
        for (i in out.indices) {
            val (a, b) = seq[(i / (sr / 2)) % seq.size]
            out[i] = 0.4 * (sin(2 * PI * a * i / sr) + sin(2 * PI * b * i / sr))
        }
        return out
    }

    /** Сплошной громкий шум без пауз — гипотеза про стук, ветер, гул. */
    private fun solidNoise(sec: Double): DoubleArray {
        val rnd = Random(11)
        return DoubleArray((sec * sr).toInt()) { (rnd.nextDouble() * 2 - 1) * 0.6 }
    }

    @Test
    fun `тишина из нулей — точно тишина`() {
        val r = AudioKind.meter(DoubleArray(sr * 5), sr)
        assertEquals(AudioKind.Kind.SILENCE, r.kind)
        assertTrue(AudioKind.line(r).startsWith("Слух (модели не подаётся): тишина"))
    }

    @Test
    fun `слогоподобные всплески — речь с паузами`() {
        val r = AudioKind.meter(syllables(6.0), sr)
        assertEquals(AudioKind.Kind.SPEECH, r.kind)
        assertTrue("провалы ${r.dipShare}", r.dipShare >= AudioKind.PAUSE_MIN)
        assertTrue("тональность ${r.topShare}", r.topShare < AudioKind.MUSIC_TOP)
    }

    @Test
    fun `ровные интервалы — музыка с тональностью`() {
        val r = AudioKind.meter(chords(6.0), sr)
        assertEquals(AudioKind.Kind.MUSIC, r.kind)
        assertTrue("тональность ${r.topShare}", r.topShare >= AudioKind.MUSIC_TOP)
    }

    @Test
    fun `короткая запись — прибор не судит`() {
        val r = AudioKind.meter(syllables(0.4), sr)
        assertEquals(AudioKind.Kind.NOT_ENOUGH, r.kind)
        assertFalse(r.heard)
    }

    @Test
    fun `ноты с перепадом громкости — музыка, тон держится сквозь перепад`() {
        // громкие ноты, за ними тихие: провалы тянут к речи, тональность — к
        // музыке; по порядку правил решает тональность — вид МУЗЫКА, число
        // провалов остаётся в строке для владельца
        val music = chords(3.0)
        val dynamic = DoubleArray(music.size) { i ->
            if ((i / sr) % 2 == 0) music[i] else music[i] * 0.2
        }
        val r = AudioKind.meter(dynamic, sr)
        assertEquals(AudioKind.Kind.MUSIC, r.kind)
        assertTrue("тональность ${r.topShare}", r.topShare >= AudioKind.MUSIC_TOP)
    }

    @Test
    fun `тихий гул — тоже тишина, хоть и не нули`() {
        val r = AudioKind.meter(syllables(4.0, loud = 0.003, soft = 0.001), sr)
        assertEquals(AudioKind.Kind.SILENCE, r.kind)
    }

    @Test
    fun `сплошной громкий шум без пауз — неясно, не речь`() {
        // гипотеза про стук и ветер: ни тишина, ни тон, ни дыхание пауз —
        // живых образцов в замере не было, ветка держится синтетикой
        val r = AudioKind.meter(solidNoise(4.0), sr)
        assertEquals(AudioKind.Kind.UNCLEAR, r.kind)
        assertFalse(r.heard)
        assertTrue(AudioKind.line(r).contains("без пауз"))
    }
}
