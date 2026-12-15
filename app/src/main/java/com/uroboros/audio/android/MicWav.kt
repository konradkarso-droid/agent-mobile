package com.uroboros.audio.android

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import com.uroboros.audio.AudioKind
import com.uroboros.audio.Wav
import com.uroboros.llm.ModelFolder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Платформенный механизм сохранения записи с экрана в WAV (разбор тракта
 * слуха, PR #254, замечание F5: «запись не сохраняется — без корпуса
 * шумных записей замер с экрана не собрать»). Чистого здесь только шов:
 * PCM и сетка на входе, файл в папке моделей на выходе; заголовок пишет
 * [Wav], сетка — приборная [AudioKind.SAMPLE_RATE], тот же бокс-вид
 * данных, что ест тракт: файл можно прогнать через слух повторно.
 *
 * ЗАЧЕМ. Живой замер (чек-листы НЕЯСНО, порогов VAD, источника микрофона)
 * требует ОДНИХ И ТЕХ ЖЕ шумных записей: записать улицу один раз и
 * держать файл, а не надеяться, что в следующий раз шум совпадёт.
 * Владелец включает сохранение строкой `wav: вкл` в «mikrofon.txt» —
 * решение владельца, как разбор и предписывает: без настройки файлы
 * не плодятся, папка моделей остаётся папкой моделей.
 *
 * ГДЕ ФАЙЛ. «zapis-ГГГГ-ММ-ДД-ЧЧ-ММ-СС.wav» в папке моделей (SAF, та
 * же, что LLM/слова/VAD и пороги): папка принадлежит владельцу — файл
 * виден любым проводником сразу. Имя с датой — замеры собираются в
 * корпус по времени записи.
 *
 * ЧЕГО НЕ ДЕЛАЕТ. Сбой молчит (null-папка, нет записи, SAF без записи):
 * настройка не повод ронять запись — замер заметит отсутствие файла,
 * строка ленты показывает НАСТРОЙКУ, а не факт платформы, тот же
 * принцип, что у эффектов (MicTuning). Голосовое прерывание агента
 * НЕ сохраняется — вызывает только экран (MainActivity): корпус
 * собирает кнопка-микрофон, не каждое срабатывание голосового
 * прерывания (AgentVoice).
 *
 * ГДЕ СВЕРЕНО: JVM-тестов у DocumentFile нет (как у [MicRecorder]) —
 * заголовок и раунд-трип WavTest, разбор настройки MicTuningTest;
 * сборкой CI и живым прогоном на устройстве владельца.
 */
object MicWav {

    /** Формат имени: секунда разрешения достаточна — записи длиннее секунды. */
    private val NAME = DateTimeFormatter.ofPattern("zapis-yyyy-MM-dd-HH-mm-ss'.wav'")

    /**
     * Сохранить PCM записи (−1..1, [AudioKind.SAMPLE_RATE] моно) в папку
     * моделей как «zapis-…wav». true — файл записан; false — любой сбой
     * (папка не выбрана, SAF без записи): молча, запись не роняется.
     */
    fun save(context: Context, pcm: DoubleArray): Boolean = runCatching {
        val app = context.applicationContext
        val folder = ModelFolder.folderUri(app) ?: return false
        val tree = DocumentFile.fromTreeUri(app, folder) ?: return false
        val file = tree.createFile("audio/wav", LocalDateTime.now().format(NAME))
            ?: return false
        val out = app.contentResolver.openOutputStream(file.uri) ?: return false
        out.use { it.write(Wav.write(pcm, AudioKind.SAMPLE_RATE)) }
        true
    }.getOrDefault(false)
}
