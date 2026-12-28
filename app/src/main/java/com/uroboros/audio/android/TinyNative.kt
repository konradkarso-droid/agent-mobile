package com.uroboros.audio.android

import com.uroboros.audio.Engines
import org.json.JSONArray

/** Один экземпляр на запись. В JNI нет общего указателя и нет ссылки на экран. */
internal class TinyNative(private val canRead: () -> Boolean) {
    private val words = StringBuilder()
    private var segments = 0

    // Вызываются из bridge.c. При остановке уже разобранные куски не выдаём.
    fun allowed() = canRead() && !Thread.currentThread().isInterrupted

    fun append(bytes: ByteArray) {
        val chunk = JSONArray(bytes.toString(Charsets.UTF_8))
        val before = words.length
        for (i in 0 until chunk.length()) {
            val word = chunk.getJSONObject(i)
            val text = word.getString("text").trim()
            if (text.isEmpty()) continue
            if (words.isNotEmpty() && !word.optBoolean("join")) words.append(' ')
            words.append(text)
        }
        if (words.length > before) segments++
    }

    private external fun recognize(model: String, vad: String, language: String, pcm: DoubleArray): Int

    fun read(pack: TinyPack, language: String, pcm: DoubleArray): Engines.AsrText {
        val start = System.nanoTime()
        val status = when {
            !allowed() -> 3
            pcm.isEmpty() -> 0
            else -> recognize(pack.model.path, pack.detector.path, language, pcm)
        }
        return result(status, language, (System.nanoTime() - start) / 1_000_000)
    }

    internal fun result(status: Int, language: String, ms: Long): Engines.AsrText {
        val reason = when {
            status == 3 || !allowed() -> "распознавание остановлено"
            status == 1 -> "не удалось открыть модель или детектор речи"
            status == 2 -> "не удалось открыть распознаватель для языка $language"
            status != 0 -> "сбой распознавания"
            words.isBlank() -> "речь не найдена"
            else -> null
        }
        val text = if (reason == null) words.toString() else null
        return Engines.AsrText(text, reason, "TinyASR · $language", if (text == null) 0 else segments, ms)
    }

    companion object {
        fun load() = System.loadLibrary("uroboros_tinyasr")
    }
}
