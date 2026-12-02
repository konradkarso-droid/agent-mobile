package com.uroboros.stand

import com.uroboros.documents.DocumentText
import org.json.JSONObject
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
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

    fun send(pairing: Pairing, id: String, text: String): String {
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
        val connection = URL("https://${pairing.address}/phone/v1/txt")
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
            connection.readTimeout = 330_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer ${pairing.token}")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val packet = JSONObject().put("id", id).put("text", text).toString().toByteArray()
            connection.setFixedLengthStreamingMode(packet.size)
            connection.outputStream.use { it.write(packet) }
            val status = connection.responseCode
            val stream = if (status == 200) connection.inputStream else connection.errorStream
            val result = stream?.use { JSONObject(DocumentText.bounded(it, 64 * 1024).decodeToString()) }
            return when (result?.optString("state")) {
                "done" -> requireNotNull(result).getString("text").also { require(status == 200 && it.isNotBlank()) }
                "unknown" -> error("Исход неизвестен. Этот номер не запускается повторно.")
                "failed" -> error("Модель не вернула текст. Сбой записан на компьютере.")
                "pair" -> error("Ключ телефона устарел или указан неверно.")
                "budget" -> error("Лимит вызовов компьютера исчерпан.")
                "conflict" -> error("У этого номера уже есть другой текст.")
                else -> error("Стенд отклонил поручение (HTTP $status).")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
