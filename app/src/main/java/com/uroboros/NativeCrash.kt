package com.uroboros

import java.io.InputStream

/**
 * Android отдаёт снимок нативного сбоя в формате protobuf.
 * Схема https://android.googlesource.com/platform/system/core/+/refs/heads/main/debuggerd/proto/tombstone.proto
 *
 * В снимке есть чужие потоки, журнал, пути и участки памяти. Прибору нужны
 * только сигнал, известная категория ошибки и относительные позиции в стеке
 * упавшего потока. Наличие библиотеки в стеке само по себе не доказывает вину.
 */
internal object NativeCrash {
    // Объявленные пределы на один снимок и глубину просмотра стека.
    const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_FRAMES = 96
    private val modules = setOf(
        "libgguf_lib.so", "libsherpa-onnx-jni.so", "libonnxruntime.so",
        "libwhisper_lib.so", "liburoboros_graph.so", "libpdfium.so",
    )
    private val library = Regex("lib[A-Za-z0-9._+-]{1,60}\\.so")
    private val buildId = Regex("[0-9a-fA-F]{8,128}")

    /** Поток закрывает вызвавший. Не сохраняем снимок даже в кэше приложения. */
    fun read(input: InputStream, pid: Int): String {
        val bytes = ByteArray(MAX_BYTES)
        var used = 0
        while (used < bytes.size) {
            val n = input.read(bytes, used, bytes.size - used)
            if (n < 0) break
            if (n == 0) return "чтение снимка прервалось"
            used += n
        }
        if (used == bytes.size && input.read() >= 0) return "снимок больше 4 МиБ"
        return try {
            describe(Message(bytes, 0, used), pid)
        } catch (_: IllegalArgumentException) {
            "не удалось разобрать снимок Android"
        }
    }

    private fun describe(root: Message, pid: Int): String {
        val tid = root.number(6)
        require(pid > 0 && root.number(5) == pid.toLong() && tid != null && tid > 0)
        val signal = when (val n = root.parts(10).firstOrNull()?.number(1)) {
            4L -> "SIGILL"
            5L -> "SIGTRAP"
            6L -> "SIGABRT"
            7L -> "SIGBUS"
            8L -> "SIGFPE"
            11L -> "SIGSEGV"
            31L -> "SIGSYS"
            null -> "сигнал неизвестен"
            else -> "сигнал $n"
        }
        val abort = root.parts(14).firstOrNull()?.text(4096).orEmpty()
        val category = listOf("NoSuchMethodError", "JNI DETECTED ERROR", "GGML_ASSERT",
            "std::bad_alloc", "Scudo ERROR", "FORTIFY", "type_error.316").firstOrNull { it in abort }
        val head = signal + (category?.let { " · $it" } ?: "")
        // Ключ карты threads — tid. Порядок записей и полей произвольный.
        val thread = root.parts(16).firstOrNull { it.number(1) == tid }?.parts(2)?.firstOrNull()
        if (thread == null || thread.number(1) != tid) return "$head · нет стека упавшего потока"
        val frames = thread.parts(4).take(MAX_FRAMES).mapIndexedNotNull { index, frame ->
            val file = frame.parts(6).firstOrNull()?.text(2048)?.substringAfterLast('/') ?: return@mapIndexedNotNull null
            if (file != "base.apk" && !library.matches(file)) return@mapIndexedNotNull null
            val offset = frame.number(1)?.takeIf { it >= 0 }?.toString(16) ?: return@mapIndexedNotNull null
            val id = frame.parts(8).firstOrNull()?.text(128)?.takeIf(buildId::matches)
            Frame(index, file, offset, id)
        }.toList()
        if (frames.isEmpty()) return "$head · нет распознанных кадров"
        // abort и обработчики Android часто занимают всё начало стека.
        val own = frames.filter { it.file in modules }
        val shown = (frames.take(2) + own.take(2)).distinct()
        val build = own.firstOrNull()?.id?.take(16)?.let { " · сборка $it" }.orEmpty()
        return "$head$build" + shown.joinToString("") { "\n  #${it.index} ${it.file}+0x${it.offset}" }
    }

    private data class Frame(val index: Int, val file: String, val offset: String, val id: String?)

    /** Срез исходного массива. Длину поля проверяем в пределах родителя до сложения. */
    private class Message(val bytes: ByteArray, val start: Int, val end: Int) {
        fun text(limit: Int) = String(bytes, start, minOf(end - start, limit), Charsets.UTF_8)
        fun number(field: Int) = fields(field, 0).firstOrNull()?.let { Cursor(it).integer() }
        fun parts(field: Int) = fields(field, 2)

        private fun fields(number: Int, wire: Int) = sequence {
            val cursor = Cursor(this@Message)
            while (cursor.pos < end) {
                val tag = cursor.integer()
                require(tag in 8..0xffffffffL)
                val type = (tag and 7).toInt()
                val length = when (type) {
                    0 -> 0L
                    1 -> 8L
                    2 -> cursor.integer()
                    5 -> 4L
                    else -> throw IllegalArgumentException()
                }
                val from = cursor.pos
                require(length in 0..(end - from).toLong())
                if (type == 0) cursor.integer() else cursor.pos += length.toInt()
                if (tag ushr 3 == number.toLong() && type == wire) yield(Message(bytes, from, cursor.pos))
            }
        }
    }

    private class Cursor(private val part: Message) {
        var pos = part.start
        fun integer(): Long {
            var result = 0L
            for (shift in 0..63 step 7) {
                require(pos < part.end)
                val b = part.bytes[pos++].toInt() and 255
                require(shift < 63 || b <= 1)
                result = result or ((b and 127).toLong() shl shift)
                if (b < 128) return result
            }
            throw IllegalArgumentException()
        }
    }
}
