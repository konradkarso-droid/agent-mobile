package com.uroboros.will.forge

import java.security.MessageDigest
import java.util.Base64

/** Квитанция относится к одному архиву. Подпись самого пакета отдельно проверяет Android. */
internal object ExpenseApk {
    private val hash = Regex("[0-9a-f]{64}")
    private val magic = byteArrayOf(80, 75, 3, 4)
    data class Request(val arguments: Array<String>, val digest: String, val pinned: String?)
    data class Artifact(val bytes: ByteArray, val certificate: String)

    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun request(project: ExpenseProject, pinned: String?, read: (String) -> String): Request {
        check(pinned == null || hash.matches(pinned)) { "Повреждён отпечаток ключа" }
        val zip = project.zip(read)
        check(zip.size <= 48 * 1024) { "Проект слишком велик для Termux. Сохраните ZIP." }
        val digest = digest(zip)
        // Данные передаём отдельными аргументами. Текст беседы в команду не попадает.
        val args = arrayOf("-c", "exec timeout -k 4 210 bash -c \"\$@\"", "_",
            read("forge-apk/expenses.sh"), "_", Base64.getEncoder().encodeToString(zip),
            digest, pinned ?: "first", if (project.chart) "diagram" else "simple")
        return Request(args, digest, pinned)
    }

    fun parse(request: Request, exit: Int, output: String): Artifact {
        val invalid = "Не удалось проверить APK. Файл не сохранён."
        check(output.length <= 90_000) { invalid }
        if (exit != 0) error(when (output.trimEnd()) {
            "FORGE_ERR stored" -> "Не удалось прочитать сохранённый отпечаток «Расходов» в Termux. Сохраните прежний ключ."
            "FORGE_ERR signer" -> "Сертификат в Termux отличается от запомненного агентом. Сохраните прежний ключ."
            "FORGE_ERR certificate" -> "Не удалось прочитать единственный сертификат APK. Проверьте версию apksigner в Termux."
            "FORGE_ERR signature" -> "Сертификат подписанного APK отличается от сохранённого в Termux. Сохраните прежний ключ."
            "FORGE_ERR size" -> "APK слишком велик для передачи через Termux. Сохраните ZIP."
            "FORGE_ERR compile", "FORGE_ERR dex", "FORGE_ERR resources", "FORGE_ERR align" ->
                "Не удалось собрать приложение в Termux. Можно сохранить ZIP."
            "FORGE_ERR sign", "FORGE_ERR verify", "FORGE_ERR package" -> invalid
            "FORGE_ERR platform", "FORGE_ERR key" -> "Сначала выполните подготовку платформы и ключа в Termux по инструкции F31."
            "FORGE_ERR space" -> "Termux не удалось создать временную папку."
            else -> if (exit == 124) "Истекло время сборки APK." else "Проверьте инструменты Termux по инструкции F31."
        })
        val fields = output.trimEnd('\r', '\n').split(' ', limit = 5)
        check(fields.size == 5 && fields[0] == "FORGE_APK1" && fields[1] == request.digest &&
            hash.matches(fields[2]) && (request.pinned == null || request.pinned == fields[2]) &&
            hash.matches(fields[3])) { invalid }
        val bytes = try { Base64.getDecoder().decode(fields[4]) } catch (_: IllegalArgumentException) { error(invalid) }
        check(bytes.size in 4..65536 && magic.indices.all { bytes[it] == magic[it] } &&
            Base64.getEncoder().encodeToString(bytes) == fields[4] && digest(bytes) == fields[3]) { invalid }
        return Artifact(bytes, fields[2])
    }
}
