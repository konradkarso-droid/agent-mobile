package com.uroboros.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Heard — строка ленты о звуковом вложении. Где сверено: синтетический Ogg
 * собирает сам прибор (Ogg.writeOpus — тот же круг, что RoundTrip), байты
 * ID3 — руками по RFC, как TagsTest. Вердикты слуха — canned-PCM на все
 * ветки прибора (речь/музыка/тишина/сплошной шум/коротко) и отказ декодера;
 * строки утверждены замером, не наугад. Живые файлы — стенд замера: 32
 * записи владельца (длительность по гранулам, строка ленты сходится с
 * метками 32/32, docs/checklist/ZAMER_SLUHA_2026-12-13.md).
 */
class HeardTest {

    /** Декодер-заглушка: контейнер уже разобран прибором, PCM — canned.
     *  Оба ручья — один canned: тесты ведут прибор и слова одинаково,
     *  раздельные сетки шва проверяет Decimate3Test. */
    private fun canned(pcm: DoubleArray): Heard.OpusDecoder =
        Heard.OpusDecoder { _, _ -> Heard.Decode.Pcm(pcm, pcm) }

    private val sr = AudioKind.SAMPLE_RATE

    /** «Речь»: плато шума 0.25 с через паузы 0.25 с — дышит (замер: провалы 6%). */
    private fun speechPcm(sec: Double = 3.0): DoubleArray {
        val rnd = kotlin.random.Random(5)
        val n = (sec * sr).toInt()
        val out = DoubleArray(n)
        var t = 0.0
        while (t < sec) {
            val block = minOf(0.25, sec - t)
            val from = (t * sr).toInt()
            val to = ((t + block) * sr).toInt()
            for (i in from until to) out[i] = (rnd.nextDouble() * 2 - 1) * 0.8
            t += 0.5
        }
        return out
    }

    /** «Музыка»: нота 440 Гц — тон собирает спектр (замер: тональность 99%). */
    private fun musicPcm(sec: Double = 3.0): DoubleArray =
        DoubleArray((sec * sr).toInt()) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / sr) * 0.5 }

    /** «Тишина»: гул у нуля (замер: громкие 0%). */
    private fun silencePcm(sec: Double = 3.0): DoubleArray =
        DoubleArray((sec * sr).toInt()) { 1e-4 }

    /** «Неясно»: сплошной громкий шум без пауз (замер: провалы 0%). */
    private fun solidPcm(sec: Double = 3.0): DoubleArray {
        val rnd = kotlin.random.Random(9)
        return DoubleArray((sec * sr).toInt()) { (rnd.nextDouble() * 2 - 1) * 0.8 }
    }

    /** Ogg/Opus: [frames] аудиокадров по 960 сэмплов — 20 мс каждый. */
    private fun voiceBytes(frames: Int, head: ByteArray = Ogg.opusHeadPacket(1, 312, 16000)): ByteArray {
        val tags = Ogg.opusTagsPacket("стенд")
        val list = (0 until frames).map { n -> ByteArray(40) { i -> ((i * 7 + n) and 0xFF).toByte() } }
        return Ogg.writeOpus(head, tags, list, 960)
    }

    // ------------------------------------------------------------------ голосовое

    @Test
    fun `длительность голосового - своя мера, целыми секундами`() {
        // 144 кадра × 960 = 138240 сэмплов → 2.88 с → «3 с» (гранулы несут preskip)
        assertEquals("[Голосовое: 3 с]", Heard.voiceLine(voiceBytes(144)))
        assertEquals("[Голосовое: 2 с]", Heard.voiceLine(voiceBytes(96)))
    }

    @Test
    fun `короткое голосовое не врёт нулём - честный отказ`() {
        // без аудиокадров гранулы не растут: (0 − 0 − 312) ≤ 0 — прибор молчит с причиной
        assertEquals("[Голосовое: длительность не сошлась]", Heard.voiceLine(voiceBytes(0)))
    }

    @Test
    fun `чужие байты - контейнер не разобрался`() {
        assertEquals("[Голосовое: контейнер не разобрался]", Heard.voiceLine(ByteArray(64) { 5 }))
        assertEquals("[Голосовое: контейнер не разобрался]", Heard.voiceLine(ByteArray(0)))
    }

    @Test
    fun `ogg без opushead - заголовок не найден`() {
        val notHead = ByteArray(19) { 'x'.code.toByte() } // тот же размер, другая магия
        assertEquals("[Голосовое: заголовок Opus не найден]", Heard.voiceLine(voiceBytes(48, notHead)))
    }

    // ------------------------------------------------------------------ музыка

    /** Кадр ID3v2.3: идентификатор, размер BE32, два флага, байт кодировки (3=UTF-8) + текст. */
    private fun id3Frame(id: String, text: String): ByteArray {
        val data = byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)
        return id.toByteArray(Charsets.US_ASCII) +
            byteArrayOf((data.size shr 24).toByte(), (data.size shr 16).toByte(),
                (data.size shr 8).toByte(), data.size.toByte()) +
            byteArrayOf(0, 0) + data
    }

    /** Файл mp3: заголовок ID3v2.3 (версия 3, без флагов, synchsafe-размер) + кадры + хвост. */
    private fun mp3Bytes(vararg frames: ByteArray): ByteArray {
        val body = if (frames.isEmpty()) ByteArray(0) else frames.reduce { acc, f -> acc + f }
        return "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0) +
            byteArrayOf(((body.size shr 21) and 0x7F).toByte(), ((body.size shr 14) and 0x7F).toByte(),
                ((body.size shr 7) and 0x7F).toByte(), (body.size and 0x7F).toByte()) +
            body + ByteArray(64)
    }

    @Test
    fun `музыка называется своими тегами`() {
        val line = Heard.audioLine(
            mp3Bytes(id3Frame("TIT2", "Чем ты дышишь"), id3Frame("TPE1", "Ирина Богушевская")),
        )
        assertEquals("[Аудио: Ирина Богушевская — Чем ты дышишь]", line)
    }

    @Test
    fun `mp3 без кадров - честное «без тегов» с именем кодека`() {
        assertEquals("[Аудио: mp3 без тегов]", Heard.audioLine(mp3Bytes()))
    }

    @Test
    fun `чужой формат - не опознан, без догадок`() {
        assertEquals("[Аудио: формат не опознан]", Heard.audioLine(ByteArray(200) { 5 }))
        assertEquals("[Аудио: формат не опознан]", Heard.audioLine(ByteArray(0)))
    }

    // ------------------------------------------------------------------ текст песни

    /** mp3 с исполнителем и названием — вход LRCLIB. */
    private fun namedMp3() = mp3Bytes(id3Frame("TIT2", "Чем ты дышишь"), id3Frame("TPE1", "Ирина Богушевская"))

    /** Шов-подмена LRCLIB: отвечает заготовленным; бросается, если спросили неча. */
    private fun lrclib(reply: Lyrics.Reply, asked: MutableList<String>? = null) = Lyrics.Http { url, _ ->
        asked?.add(url)
        reply
    }

    @Test
    fun `музыка с тегами - текст песни в той же скобке, целиком`() {
        val line = Heard.audioLine(
            namedMp3(),
            lrclib(Lyrics.Reply.Body("""{"plainLyrics":"первая\nвторая"}""")),
        )
        assertEquals(
            "[Аудио: Ирина Богушевская — Чем ты дышишь · текст (LRCLIB, 2 строки): «первая\nвторая»]",
            line,
        )
    }

    @Test
    fun `текста на сервере нет - строка честная, без вины сети`() {
        assertEquals(
            "[Аудио: Ирина Богушевская — Чем ты дышишь · текста на LRCLIB нет]",
            Heard.audioLine(namedMp3(), lrclib(Lyrics.Reply.NotFound)),
        )
    }

    @Test
    fun `сеть не достучалась - причина в строке`() {
        assertEquals(
            "[Аудио: Ирина Богушевская — Чем ты дышишь · текст не спросить — HTTP 500]",
            Heard.audioLine(namedMp3(), lrclib(Lyrics.Reply.Failed("HTTP 500"))),
        )
    }

    @Test
    fun `без исполнителя текст не спрашивается вовсе`() {
        val asked = ArrayList<String>()
        assertEquals(
            "[Аудио: Чем ты дышишь]",
            Heard.audioLine(
                mp3Bytes(id3Frame("TIT2", "Чем ты дышишь")),
                lrclib(Lyrics.Reply.Body("""{"plainLyrics":"x"}"""), asked),
            ),
        )
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `шов не подан - строка прежняя, без похода за текстом`() {
        assertEquals("[Аудио: Ирина Богушевская — Чем ты дышишь]", Heard.audioLine(namedMp3()))
    }

    @Test
    fun `без тегов текста не ищет - спросить не по кому`() {
        val asked = ArrayList<String>()
        assertEquals(
            "[Аудио: mp3 без тегов]",
            Heard.audioLine(mp3Bytes(), lrclib(Lyrics.Reply.Body("""{"plainLyrics":"x"}"""), asked)),
        )
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `строка для ленты - в скобках, как у документов`() {
        assertTrue(Heard.voiceLine(voiceBytes(48)).startsWith("[Голосовое: "))
        assertTrue(Heard.audioLine(mp3Bytes()).startsWith("[Аудио: "))
    }

    // ------------------------------------------------------------------ вердикт слуха

    @Test
    fun `речь - вид и решившее число с чертой из прибора`() {
        assertEquals(
            "[Голосовое: 3 с · слух: речь — провалы 6% при черте 2%]",
            Heard.voiceLine(voiceBytes(144), canned(speechPcm())),
        )
    }

    @Test
    fun `музыка - тональность с музыкальной чертой`() {
        assertEquals(
            "[Голосовое: 3 с · слух: музыка — тональность 99% при черте 33%]",
            Heard.voiceLine(voiceBytes(144), canned(musicPcm())),
        )
    }

    @Test
    fun `тишина - громкие с чертой тишины`() {
        assertEquals(
            "[Голосовое: 3 с · слух: тишина — громкие 0% при черте 10%]",
            Heard.voiceLine(voiceBytes(144), canned(silencePcm())),
        )
    }

    @Test
    fun `сплошной звук без пауз - неясно, с числом`() {
        assertEquals(
            "[Голосовое: 3 с · слух: сплошной звук без пауз — провалы 0% при черте 2%]",
            Heard.voiceLine(voiceBytes(144), canned(solidPcm())),
        )
    }

    @Test
    fun `неясно - слова пускаются, но без ручательства`() {
        assertEquals(
            "[Голосовое: 3 с · слух: сплошной звук без пауз — провалы 0% при черте 2%" +
                " · слова: «речь поверх гула» (без ручательства)]",
            Heard.voiceLine(voiceBytes(144), canned(solidPcm()), asrWords("речь поверх гула")),
        )
    }

    @Test
    fun `короче секунды - прибор не судит, строка не врёт`() {
        assertEquals(
            "[Голосовое: 3 с · слух: короче секунды, не сужу]",
            Heard.voiceLine(voiceBytes(144), canned(DoubleArray((0.3 * sr).toInt()) { 1e-2 })),
        )
    }

    @Test
    fun `отказ декодера - слух молчит с причиной, длительность остаётся`() {
        val refused = Heard.OpusDecoder { _, _ -> Heard.Decode.Refused("стенд: Concentus нет") }
        assertEquals(
            "[Голосовое: 3 с · слух: не услышано — стенд: Concentus нет]",
            Heard.voiceLine(voiceBytes(144), refused),
        )
    }

    @Test
    fun `декодер не подан - строка прежняя, слух не приписан`() {
        assertEquals("[Голосовое: 3 с]", Heard.voiceLine(voiceBytes(144)))
    }

    @Test
    fun `битый контейнер - декодер не нужен, отказ контейнера прежний`() {
        assertEquals(
            "[Голосовое: контейнер не разобрался]",
            Heard.voiceLine(ByteArray(64) { 5 }, canned(speechPcm())),
        )
    }

    // ------------------------------------------------------------------ слова

    /** ASR-подмена: слова заготовлены, движок не грузится. */
    private fun asrWords(
        text: String?,
        reason: String? = null,
        spentMs: Long = 0,
        vadMs: Long = -1,
    ) = object : Engines.AsrEngine {
        override fun transcribe(pcm: DoubleArray) =
            if (text != null) Engines.AsrText.of(text, "стенд", 2)
                .let { it.copy(spentMs = spentMs, vadMs = vadMs) }
            else Engines.AsrText(null, reason ?: "модель слов не загружена", "стенд", 0, spentMs, vadMs)
    }

    @Test
    fun `речь - слова в строке следом за вердиктом`() {
        assertEquals(
            "[Голосовое: 3 с · слух: речь — провалы 6% при черте 2% · слова: «привет, как дела»]",
            Heard.voiceLine(voiceBytes(144), canned(speechPcm()), asrWords("привет, как дела")),
        )
    }

    @Test
    fun `слова с переводами строк - строка одна, без переносов`() {
        assertEquals(
            "[Голосовое: 3 с · слух: речь — провалы 6% при черте 2% · слова: «привет как дела»]",
            Heard.voiceLine(voiceBytes(144), canned(speechPcm()), asrWords("привет\n\n  как\tдела ")),
        )
    }

    @Test
    fun `слова голосового измеримы - время движка и VAD-остаток в строке`() {
        // Выбор модели base/small и свип порогов VAD читаются с той же
        // строки ленты, что и у записи с экрана — форма одна.
        assertEquals(
            "[Голосовое: 3 с · слух: речь — провалы 6% при черте 2% · " +
                "слова: «привет» · 0.8 с на 3.0 с · VAD оставил 2.4 из 3.0 с]",
            Heard.voiceLine(
                voiceBytes(144), canned(speechPcm()),
                asrWords("привет", spentMs = 800, vadMs = 2400),
            ),
        )
    }

    @Test
    fun `музыка - слов не спрашивают, движок сочиняет`() {
        assertEquals(
            "[Голосовое: 3 с · слух: музыка — тональность 99% при черте 33%]",
            Heard.voiceLine(voiceBytes(144), canned(musicPcm()), asrWords("выдуманная строка песни")),
        )
    }

    @Test
    fun `тишина - слов нет, вёрстка прежняя`() {
        assertEquals(
            "[Голосовое: 3 с · слух: тишина — громкие 0% при черте 10%]",
            Heard.voiceLine(voiceBytes(144), canned(silencePcm()), asrWords("слова не званы")),
        )
    }

    @Test
    fun `короче секунды - прибор не судит, слова не читаются`() {
        assertEquals(
            "[Голосовое: 3 с · слух: короче секунды, не сужу]",
            Heard.voiceLine(
                voiceBytes(144), canned(DoubleArray((0.3 * sr).toInt()) { 1e-2 }), asrWords("рано"),
            ),
        )
    }

    @Test
    fun `движок промолчал - причина названа в строке`() {
        assertEquals(
            "[Голосовое: 3 с · слух: речь — провалы 6% при черте 2% · слова не прочитаны — движок слов (whisper) молчит: модель слов не загружена]",
            Heard.voiceLine(voiceBytes(144), canned(speechPcm()), asrWords(null)),
        )
    }

    @Test
    fun `отказ слов - движок назван по имени, декода в нём нет, слух и слова раздельны`() {
        val line = Heard.voiceLine(
            voiceBytes(144), canned(speechPcm()),
            asrWords(null, reason = "в папке моделей нет ggml-*.bin — модель слов не положена"),
        )
        // Слух услышал речь — своя часть строки; слова — своя, отказ движком.
        assertTrue(line, line.contains("слух: речь — провалы"))
        assertTrue(
            line,
            line.contains("слова не прочитаны — движок слов (whisper) молчит: в папке моделей нет ggml-*.bin — модель слов не положена"),
        )
        // Декод — не про слова: слова «декод» в отказе слов нет.
        assertFalse(line, line.contains("декод"))
    }

    @Test
    fun `ASR не подан при речи - прежняя строка без слов`() {
        assertEquals(
            "[Голосовое: 3 с · слух: речь — провалы 6% при черте 2%]",
            Heard.voiceLine(voiceBytes(144), canned(speechPcm())),
        )
    }

    @Test
    fun `отказ декодера - слова не читаются, PCM нет`() {
        val refused = Heard.OpusDecoder { _, _ -> Heard.Decode.Refused("стенд: Concentus нет") }
        assertEquals(
            "[Голосовое: 3 с · слух: не услышано — стенд: Concentus нет]",
            Heard.voiceLine(voiceBytes(144), refused, asrWords("нечем слушать")),
        )
    }

    // ---------------------------------------------------------- слова человека

    @Test
    fun `слова человека - из строки о голосовом берутся только сказанные слова`() {
        val line = Heard.voiceLine(voiceBytes(144), canned(speechPcm()), asrWords("привет, как дела"))
        assertEquals("привет, как дела", Heard.ownerWords(line))
    }

    @Test
    fun `молчание движка слов - слов человека нет, причина в них не попадает`() {
        val line = Heard.voiceLine(
            voiceBytes(144), canned(speechPcm()),
            asrWords(null, "модель слов не открылась — файл битый или не whisper GGML"),
        )
        assertTrue(line, line.contains("файл битый"))
        assertEquals("", Heard.ownerWords(line))
    }

    @Test
    fun `подпись к голосовому остаётся словами человека`() {
        val read = Heard.voiceLine(voiceBytes(144), canned(speechPcm()), asrWords("привет")) + "\nподпись"
        assertEquals("привет\nподпись", Heard.ownerWords(read))
        val unread = Heard.voiceLine(voiceBytes(144), canned(speechPcm()), asrWords(null, "тишина")) + "\nподпись"
        assertEquals("подпись", Heard.ownerWords(unread))
    }

    @Test
    fun `обычный текст возвращается как есть, в том числе про файл`() {
        assertEquals("пришли файл", Heard.ownerWords("пришли файл"))
        assertEquals("", Heard.ownerWords(""))
    }

    @Test
    fun `строка об аудио без подписи слов человека не несёт`() {
        assertEquals("", Heard.ownerWords("[Аудио: mp3 без тегов]"))
        assertEquals("подпись", Heard.ownerWords("[Аудио: mp3 без тегов]\nподпись"))
    }

    @Test
    fun `голосовое перепроверяет исходник для слов и отделяет показания от просьбы`() {
        val words = speechPcm()
        val decoder = Heard.OpusDecoder { _, _ -> Heard.Decode.Pcm(musicPcm(), words) }
        var signal = VoiceInput.Opinion.ABSENT
        var calls = 0
        val engine = object : VoiceInput.WithDetector {
            override fun probe(pcm: DoubleArray): VoiceInput.Opinion {
                assertTrue(words === pcm)
                return signal
            }
            override fun transcribe(pcm: DoubleArray): Engines.AsrText {
                assertTrue(words === pcm)
                calls++
                return Engines.AsrText("мой вопрос", null, "TinyASR", 1)
            }
        }
        val missed = Heard.voiceLine(voiceBytes(144), decoder, engine)
        assertTrue(missed.contains("Silero не подтвердил речь"))
        assertEquals("", Heard.ownerWords(missed))
        assertEquals(0, calls)
        signal = VoiceInput.Opinion.SPEECH
        val line = Heard.voiceLine(voiceBytes(144), decoder, engine)
        assertTrue(line.contains("музыка"))
        assertTrue(line.contains("Silero слышит речь"))
        assertEquals("мой вопрос", Heard.ownerWords(line))
        assertEquals(1, calls)
    }
}
