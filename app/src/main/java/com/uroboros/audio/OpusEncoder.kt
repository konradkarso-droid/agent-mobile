package com.uroboros.audio

/**
 * L1-шов кодирования моно PCM 48 кГц в пакеты Opus для Ogg.
 * Android-реализация обязана ограничивать время ожидания и возвращать
 * причину отказа вместо пустого успешного результата.
 */
interface OpusEncoder {

    fun encode(pcm48k: FloatArray): Result

    companion object {
        const val SAMPLE_RATE = 48000
        const val FRAME_SAMPLES = 960
    }

    sealed interface Result {
        data class Encoded(
            val head: ByteArray,
            val tags: ByteArray,
            val frames: List<ByteArray>,
        ) : Result

        data class Refused(val why: String) : Result
    }
}
