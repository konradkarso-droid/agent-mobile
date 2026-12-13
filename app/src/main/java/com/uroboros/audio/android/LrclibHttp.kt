package com.uroboros.audio.android

import com.uroboros.audio.Lyrics
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * HTTP-шов прибора «текст» ([Lyrics.Http]) на телефоне: OkHttp — уже в
 * зависимостях, отдельного клиента LRCLIB не требует. Платформенный слой
 * L2, как [OpusMediaCodec] и [MicRecorder] в этой же папке; чистая логика
 * запроса и разбора — в [Lyrics] (L1), здесь только сеть.
 *
 * КАК ЗОВЁТСЯ. Таймаут — от прибора ([Lyrics.TIMEOUT_MS]), не свой: текст
 * трека не дороже хода, и решение о сроке лежит у того, кто обещал его в
 * строке. Имя приложения в User-Agent — просьба LRCLIB к клиентам:
 * сервер бесплатный и без ключа, честное имя в запросе дешевле блокировки.
 *
 * ОТВЕТЫ, НЕ КОДЫ: 200 — тело; 404 — «на сервере нет» (это не ошибка сети,
 * прибор зовёт это Missing); всё прочее и сети — «не достучались» с
 * причиной. Причина берётся словами сервера, не стеком: строка ленты
 * читается человеком.
 *
 * ГДЕ СВЕРЕНО: контракт и ветки — LyricsTest на canned-ответах; живой
 * прогон LRCLIB теми же запросами — docs/checklist/TEKSTY_TREKOV_
 * 2026-12-13.md (стенд, не JVM-тест: сеть в юнит-тестах не живёт).
 */
object LrclibHttp : Lyrics.Http {

    private val base = OkHttpClient()

    override fun get(url: String, timeoutMs: Int): Lyrics.Reply {
        val client = base.newBuilder()
            .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()
        val call = client.newCall(
            Request.Builder().url(url).header("User-Agent", "Uroboros-agent (audio layer)").build(),
        )
        return try {
            call.execute().use { response ->
                when {
                    response.code == 200 -> Lyrics.Reply.Body(response.body?.string() ?: "")
                    response.code == 404 -> Lyrics.Reply.NotFound
                    else -> Lyrics.Reply.Failed("HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            Lyrics.Reply.Failed(e.message ?: "сеть")
        }
    }
}
