package com.uroboros

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Перехват необработанного Java-исключения: пишет стек в файл ДО смерти процесса.
 *  Система для REASON_CRASH стек не хранит (ComaCause берёт только description).
 *  Чистый JVM: каталог передаёт вызвавший. Падение НЕ глотает — зовёт прежний
 *  обработчик, процесс умирает штатно, кому система фиксирует. Только запись/чтение. */
internal object JavaCrash {
    private const val KEEP = 3

    fun install(dir: File) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write(dir, t, e) }
            prev?.uncaughtException(t, e)
        }
    }

    fun write(dir: File, thread: Thread, error: Throwable, now: Long = System.currentTimeMillis()) {
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        File(dir, "java-$stamp-$now.txt").writeText("поток: ${thread.name}\n" + error.stackTraceToString())
        dir.listFiles()?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
    }

    fun latest(dir: File): String? =
        dir.listFiles()?.maxByOrNull { it.name }?.let { runCatching { it.readText() }.getOrNull() }
}
