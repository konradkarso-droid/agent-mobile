package com.uroboros.stand

import com.uroboros.documents.DocumentText
import org.json.JSONObject
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Private, certificate-pinned connection to the desktop TXT pilot. */
internal object PhoneStand {
    private const val LIMIT = 12 * 1024
    private val pinFormat = Regex("[a-fA-F0-9]{64}")
    private val tokenFormat = Regex("[A-Za-z0-9_-]{32}")

    data class Pairing(val address: String, val pin: String, val token: String)

    fun pairing(rawAddress: String, rawPin: String, rawToken: String): Pairing {
        val parts = rawAddress.trim().split(":")
        val host = parts.first().split(".")
        val octets = host.mapNotNull { it.toIntOrNull()?.takeIf { value -> value in 0..255 && value.toString() == it } }
        val port = parts.getOrNull(1)?.toIntOrNull()
        require(parts.size == 2 && octets.size == 4 && port != null && port in 1024..65535) {
            "Укажите локальный IPv4 и порт из терминала компьютера."
        }
        require(octets[0] == 10 || octets[0] == 127 ||
                (octets[0] == 172 && octets[1] in 16..31) || (octets[0] == 192 && octets[1] == 168)) {
            "Допускается только локальный адрес."
        }
        val pin = rawPin.trim()
        val token = rawToken.trim()
        require(pinFormat.matches(pin) && tokenFormat.matches(token)) {
            "Сверьте отпечаток TLS и ключ телефона с терминалом компьютера."
        }
        return Pairing("${host.joinToString(".")}:$port", pin.lowercase(), token)
    }

    fun fingerprint(pairing: Pairing, text: String): String {
        require(text.isNotBlank() && text.toByteArray().size <= LIMIT) { "Нужен непустой TXT до 12 КиБ." }
        return sha256("${pairing.address}\n${pairing.pin}\n$text".toByteArray())
    }

    // У чтения нет права создать новый номер даже при потере локальной записи.
    fun requestId(saved: String?, receiptOnly: Boolean, store: (String) -> Boolean): String {
        if (saved != null) return validId(saved)
        check(!receiptOnly) { "Нет номера для этого TXT и компьютера. Проверьте файл, адрес и отпечаток." }
        return UUID.randomUUID().toString().also {
            check(store(it)) { "Номер поручения не удалось сохранить" }
        }
    }

    private fun validId(id: String): String {
        require(id.length == 36 && runCatching { UUID.fromString(id).toString() }.getOrNull() == id) {
            "Номер поручения повреждён. Запрос не отправлен."
        }
        return id
    }

    fun send(pairing: Pairing, id: String, text: String): String {
        require(text.isNotBlank() && text.toByteArray().size <= LIMIT) { "Нужен непустой TXT до 12 КиБ." }
        return exchange(pairing, validId(id), text)
    }

    fun receipt(pairing: Pairing, id: String): String = exchange(pairing, validId(id), null)

    internal fun answer(status: Int, result: JSONObject?): String {
        // При потоковой отправке некоторые реализации HTTPS не отдают тело ответа 401.
        if (status == 401) error("Ключ телефона устарел или указан неверно.")
        return when (result?.optString("state")) {
            "done" -> (result.opt("text") as? String)?.takeIf { status == 200 && it.isNotBlank() }
                ?: error("Компьютер не подтвердил готовую сводку.")
            "absent" -> error("Компьютер не нашёл поручение. Текст повторно не отправлен.")
            "unknown" -> error("Исход неизвестен. Проверьте поручение на компьютере.")
            "failed" -> error("Модель не вернула текст. Сбой записан на компьютере.")
            "pair" -> error("Ключ телефона устарел или указан неверно.")
            "budget" -> error("Лимит вызовов компьютера исчерпан.")
            "conflict" -> error("У этого номера уже есть другой текст.")
            else -> error("Стенд отклонил поручение (HTTP $status).")
        }
    }

    private fun exchange(pairing: Pairing, id: String, text: String?): String {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw CertificateException("Проверка серверного сертификата.")
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("Стенд не предъявил сертификат.")
                leaf.checkValidity()
                if (sha256(leaf.encoded) != pairing.pin) throw CertificateException("Отпечаток стенда не совпал.")
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val suffix = if (text == null) "/$id" else ""
        val connection = URL("https://${pairing.address}/phone/v1/txt$suffix")
            .openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        try {
            connection.sslSocketFactory = tls.socketFactory
            // The manually verified leaf fingerprint identifies the host for this LAN connection.
            connection.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, session ->
                val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                leaf != null && sha256(leaf.encoded) == pairing.pin
            }
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = if (text == null) 15_000 else 330_000
            connection.requestMethod = if (text == null) "GET" else "POST"
            connection.useCaches = false
            connection.setRequestProperty("Authorization", "Bearer ${pairing.token}")
            if (text != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val packet = JSONObject().put("id", id).put("text", text).toString().toByteArray()
                connection.setFixedLengthStreamingMode(packet.size)
                connection.outputStream.use { it.write(packet) }
            }
            val status = connection.responseCode
            if (status == 401) return answer(status, null)
            val stream = if (status == 200) connection.inputStream else connection.errorStream
            val result = stream?.use { JSONObject(DocumentText.bounded(it, 64 * 1024).decodeToString(throwOnInvalidSequence = true)) }
            return answer(status, result)
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
