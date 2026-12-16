package com.uroboros.audio.android

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Скачивание одного файла: общая часть [VoiceStore] и [WhisperStore] (слой L2).
 * Файл пишется во временное имя рядом (`.part`), по окончании сверяется размер,
 * и только потом файл переименовывается на место: на месте лежит либо целый
 * файл, либо ничего. Временный файл при любом отказе стирается.
 *
 * ЧЕГО НЕ УМЕЕТ: докачки нет — оборванный файл качается заново целиком;
 * контрольных сумм нет, сверяется только размер, который объявляет вызывающий.
 * Последний экзамен — открыть файл тем, кому он нужен.
 */
internal object FileFetch {

    /** Временное имя для [dest]; по нему же считается прогресс незаконченного файла. */
    fun partOf(dest: File): File = File(dest.parentFile, dest.name + ".part")

    /**
     * Скачать [url] в [dest]. null — готово; иначе причина строкой. [label] — как
     * файл назван в причине: по ней видно, какой именно файл не пришёл.
     */
    fun fetch(client: OkHttpClient, url: String, dest: File, size: Long, label: String): String? {
        val part = partOf(dest)
        runCatching { part.delete() }
        dest.parentFile?.mkdirs()
        return try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return failed(part, "сервер отдал ${response.code} на $label")
                val body = response.body ?: return failed(part, "сервер отдал пустой файл $label")
                body.byteStream().use { input ->
                    part.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                when {
                    part.length() != size -> failed(part, "файл $label скачался не целиком (${part.length()} из $size)")
                    !part.renameTo(dest) -> failed(part, "файл $label не записался")
                    else -> null
                }
            }
        } catch (e: Exception) {
            failed(part, "сеть не дала скачать $label: ${e.javaClass.simpleName}")
        }
    }

    private fun failed(part: File, why: String): String {
        runCatching { part.delete() }
        return why
    }
}
