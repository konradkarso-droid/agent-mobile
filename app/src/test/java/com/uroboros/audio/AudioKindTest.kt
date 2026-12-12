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
 * слогоподобные всплески шума, ровные ноты. Пороги объявлены без подгонки —
 * тест проверяет, что правила решают синтетику правильно, а не что пороги
 * «выглядят хорошо».
 */
class AudioKindTest {

    private val sr = 16000

    /** Слоги: шумовые всплески с тихими промежутками, как паузы между словами. */
    private fun syllables(sec: Double, loud: Double = 0.6, soft: Double = 0.06): DoubleArray {
        val rnd = Random(7)
        val out = DoubleArray((sec * sr).toInt())
        var i = 0
        while (i < out.size) {
            val amp = if ((i / sr.toInt()) % 2 == 0) loud else soft // чередование по полсекунды
            out[i] = (rnd.nextDouble() * 2 - 1) * amp
            i++
        }
        return out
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

    @Test
    fun `тишина из нулей — точно тишина`() {
        val r = AudioKind.meter(DoubleArray(sr * 5), sr)
        assertEquals(AudioKind.Kind.SILENCE, r.kind)
        assertTrue(r.certain)
        assertTrue(AudioKind.line(r).startsWith("Слух (модели не подаётся): тишина"))
    }

    @Test
    fun `слогоподобные всплески — речь с провалами`() {
        val r = AudioKind.meter(syllables(6.0), sr)
        assertEquals(AudioKind.Kind.SPEECH, r.kind)
        assertTrue("провалы ${r.dipShare}", r.dipShare >= AudioKind.SPEECH_DIP)
        assertTrue("тональность ${r.topShare}", r.topShare < AudioKind.MUSIC_TOP)
    }

    @Test
    fun `ровные интервалы — музыка с тональностью`() {
        val r = AudioKind.meter(chords(6.0), sr)
        assertEquals(AudioKind.Kind.MUSIC, r.kind)
        assertTrue("тональность ${r.topShare}", r.topShare >= AudioKind.MUSIC_TOP)
        assertTrue("провалы ${r.dipShare}", r.dipShare < AudioKind.SPEECH_DIP)
    }

    @Test
    fun `короткая запись — прибор не судит`() {
        val r = AudioKind.meter(syllables(0.4), sr)
        assertEquals(AudioKind.Kind.NOT_ENOUGH, r.kind)
        assertFalse(r.heard)
    }

    @Test
    fun `тональные кадры с перепадом громкости — признаки противоречат, неясно`() {
        // громкие ноты, за ними тихие, но всё ещё громкие и тональные: доля
        // провалов тянет к речи, тональность — к музыке; ветви 3 и 4 схвачены
        // обе — вид НЕЯСНО, уверенности нет
        val music = chords(3.0)
        val dynamic = DoubleArray(music.size) { i ->
            if ((i / sr) % 2 == 0) music[i] else music[i] * 0.2
        }
        val r = AudioKind.meter(dynamic, sr)
        assertEquals(AudioKind.Kind.UNCLEAR, r.kind)
        assertFalse(r.certain)
        assertTrue(AudioKind.line(r).contains("признаки противоречат"))
    }

    @Test
    fun `тихий гул — тоже тишина, хоть и не нули`() {
        val r = AudioKind.meter(syllables(4.0, loud = 0.003, soft = 0.001), sr)
        assertEquals(AudioKind.Kind.SILENCE, r.kind)
    }
}
