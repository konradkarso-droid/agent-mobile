package com.uroboros.audio

import com.uroboros.audio.AudioKind.Kind
import com.uroboros.audio.VoiceInput.Opinion
import org.junit.Assert.*
import org.junit.Test

class VoiceInputTest {
    private val pcm = DoubleArray(32_000) { 0.0001 }

    private class Reader(val signal: Opinion?) : VoiceInput.WithDetector {
        val calls = mutableListOf<String>()
        override fun probe(pcm: DoubleArray): Opinion? {
            calls.add("Silero")
            return signal
        }
        override fun transcribe(pcm: DoubleArray): Engines.AsrText {
            calls.add("TinyASR")
            return Engines.AsrText("тихая фраза", null, "TinyASR", 1)
        }
    }

    @Test
    fun `обычный путь и неясный звук не запускают дополнительную проверку`() {
        for (kind in listOf(Kind.SPEECH, Kind.UNCLEAR)) {
            val reader = Reader(Opinion.FAILED)
            val read = VoiceInput.read(kind, pcm, reader)
            assertNull(read.opinion)
            assertEquals("тихая фраза", read.words?.text)
            assertEquals(listOf("TinyASR"), reader.calls)
        }
        val reader = Reader(Opinion.SPEECH)
        assertNull(VoiceInput.read(Kind.NOT_ENOUGH, pcm, reader).words)
        assertTrue(reader.calls.isEmpty())
    }

    @Test
    fun `при отказе только положительная проверка допускает одну расшифровку`() {
        for (kind in listOf(Kind.MUSIC, Kind.SILENCE)) {
            for (opinion in Opinion.entries + null) {
                val reader = Reader(opinion)
                val read = VoiceInput.read(kind, pcm, reader)
                assertEquals(opinion, read.opinion)
                if (opinion == Opinion.SPEECH) {
                    assertEquals(listOf("Silero", "TinyASR"), reader.calls)
                    assertNotNull(read.words)
                } else {
                    assertEquals(listOf("Silero"), reader.calls)
                    assertNull(read.words)
                }
            }
        }
    }

    @Test
    fun `тихая диктовка сохраняет первичный замер и правила отправки`() {
        val r = MicLine.read(pcm, 2000, Reader(Opinion.SPEECH))
        assertEquals(Kind.SILENCE, r.metered.kind)
        assertTrue(r.line.contains("тишина"))
        assertTrue(r.line.contains("Silero слышит речь"))
        assertEquals(MicTurn.Read.Turn("тихая фраза"), MicTurn.of(r.metered, r.words, true, r.opinion))
        assertEquals(MicTurn.Read.NotTurn("без наушников"), MicTurn.of(r.metered, r.words, false, r.opinion))
        assertTrue(MicTurn.of(r.metered, null, true, r.opinion) is MicTurn.Read.NotTurn)
        assertTrue(MicTurn.of(r.metered, r.words, true) is MicTurn.Read.NotTurn)
        for (kind in listOf(Kind.UNCLEAR, Kind.NOT_ENOUGH)) {
            assertTrue(MicTurn.of(r.metered.copy(kind = kind), r.words, true, r.opinion) is MicTurn.Read.NotTurn)
        }
    }
}
