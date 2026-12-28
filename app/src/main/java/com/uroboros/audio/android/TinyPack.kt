package com.uroboros.audio.android

import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Обе части нужны вместе. Публикуем каталог только после проверки обеих. */
internal class TinyPack(
    private val root: File,
    private val speech: Part = MODEL,
    private val vad: Part = DETECTOR,
) {
    companion object {
        const val REVISION = "39021c5372df3d311c9968583c60331e03ab097b"
        const val BASE = "https://raw.githubusercontent.com/dkaraush/tinyasr/$REVISION/models"
        private val MODEL = Part(
            "en-ru-uk.tzf", 33_400_935, 38_257_705,
            "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
            "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69",
        )
        private val DETECTOR = Part(
            "silero_vad.onnx", 1_936_861, 2_204_103,
            "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
            "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
        )
    }

    class Part(val name: String, val compressed: Long, val size: Long, val archiveHash: String, val hash: String) {
        fun valid(file: File) = file.isFile && file.length() == size && digest(file) == hash

        fun unpack(archive: File, output: File) {
            check(archive.length() == compressed && digest(archive) == archiveHash) {
                "не прошла проверка архива $name"
            }
            GZIPInputStream(archive.inputStream().buffered()).use { input ->
                output.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
            }
            check(valid(output)) { "не прошла проверка файла $name" }
        }

        private fun digest(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            DigestInputStream(file.inputStream(), md).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (input.read(buffer) != -1) Unit
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private val dir = File(root, REVISION)
    val model = File(dir, speech.name)
    val detector = File(dir, vad.name)
    private val parts = listOf(speech, vad)

    // На экране — только размер. Проверка содержимого идёт в фоне до первого открытия.
    fun present() = parts.all { File(dir, it.name).length() == it.size }

    fun valid() = speech.valid(model) && vad.valid(detector)

    fun install(fetch: (Part, File) -> Unit) {
        val stage = File(root, "$REVISION.part")
        stage.deleteRecursively()
        check(stage.mkdirs()) { "не удалось создать папку TinyASR" }
        try {
            for (part in parts) {
                val archive = File(stage, part.name + ".gz")
                fetch(part, archive)
                part.unpack(archive, File(stage, part.name))
                check(archive.delete()) { "не удалось удалить временный архив" }
            }
            // Сюда попадаем только при отсутствии или повреждении старого набора.
            if (dir.exists()) check(dir.deleteRecursively()) { "не удалось заменить повреждённую модель" }
            check(stage.renameTo(dir)) { "не удалось сохранить модель" }
        } finally {
            stage.deleteRecursively()
        }
    }
}
