package com.uroboros.audio.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.uroboros.ProcessObjects
import com.uroboros.audio.AudioGate
import com.uroboros.audio.AudioKind
import com.uroboros.audio.Engines
import com.uroboros.audio.MicLine
import com.uroboros.audio.Speech
import com.uroboros.safety.SafetyZone
import kotlinx.coroutines.flow.StateFlow

/**
 * Голос агента на телефоне: конвейер «закрытый ответ → фразы → синтез →
 * звук» и голосовое прерывание — слой L2, дирижёр над остальными швами
 * этой папки ([RuslanVoice], [SystemVoice], [SpeechPlayer],
 * [MicRecorder], [VoiceStore]). Потребитель один — экран приложения
 * (MainActivity): озвучивается ответ, ЛЕГШИЙ в ленту, ходом с экрана.
 *
 * ЧТО ЗНАЧИТ «СРАЗУ» И ПОЧЕМУ НЕ ПО ТОКЕНАМ. Ответ экрана пишется по
 * токенам, но лестница (llm.AnswerLadder) может его отбросить ПОСЛЕ
 * показа: повтор, зеркало, порча слов. Показанный и убранный — «не
 * говорил» (см. ConversationTurns.Outcome.Ran.kept), а голос не может
 * взять сказанное назад: озвучивается ТОЛЬКО закрывшийся ход. Плата —
 * голос ждёт конца генерации; выигрыш — агент не скажет вслух того, за
 * чем стена не признала его ответом.
 *
 * ДВА ЭШЕЛОНА. Первый — ruslan ([RuslanVoice]), второй — системный
 * синтез ([SystemVoice]): нет модели или она не открылась — говорит
 * система. Выбор на каждом ответе, отказ не запоминается. Молчание обоих
 * названо строкой прибора (Speech.meter).
 *
 * ПРЕРЫВАНИЕ — ИНИЦИАТИВА ПЕРЕД ХОДОМ, не отдельная подсистема: чужой
 * вопрос, нажатие или голос останавливают речь с затуханием
 * (SpeechPlayer), и всё. Голосовое прерывание слушает тем же слухом с
 * экрана (MicRecorder + AudioKind): в НАУШНИКАХ — эха нет, устойчивая
 * речь (600 мс) гасит голос, а дослушанная тишина (1,5 с) завершает
 * запись строкой ленты «Слух с экрана» (MicLine) — той же, что кнопка.
 * Числа — объявленные, не подобранные; где их мерить на живых
 * перебиваниях — строка «Голос:». Без наушников — только нажатие и
 * новый вопрос: динамик слышал бы сам агент, и голос перебивал бы себя.
 *
 * ЧЕГО НЕ УМЕЕТ: инициатива и ночные сообщения службы не озвучиваются —
 * только ходы, закрытые с экрана (озвучить службу — отдельное решение
 * владельца); кэша сказанного нет (повторная озвучка синтезирует заново);
 * потолка времени синтеза нет — зависший движок держит поток молча (на
 * живых фразах не наблюдалось, строка прибора покажет); RTF не выбирает
 * эшелон сам — меряется и показывается, решение за владельцем.
 */
object AgentVoice {

    /** Настройки голоса: включён ли. */
    private const val PREFS = "voice"
    private const val KEY_ON = "on"

    /** Отбой текущему ответу; свой токен у каждого конвейера (см. [say]). */
    private class Cancel {
        @Volatile
        var on = false
    }

    @Volatile
    private var current: Cancel? = null

    /** Идёт ли речь прямо сейчас (для экрана и прерываний). */
    @Volatile
    var speaking = false
        private set

    /** Показание прибора последнего ответа: строка для «Подробно». */
    @Volatile
    private var lastMeter: String? = null

    /** Кем прерван последний ответ; null — договорил или не начинал. */
    @Volatile
    private var interruptedBy: String? = null

    /** Смонтирован ли системный эшелон (памятка последней попытки). */
    @Volatile
    private var systemReady = false

    private val main = Handler(Looper.getMainLooper())

    /** Экран возвращает один замер, чтобы не повторять ASR перед решением. */
    fun interface Hearing {
        /** Замер и строка ленты о записи [pcm] (моно 16 кГц) длиной [millis]. */
        fun read(pcm: DoubleArray, millis: Long): MicLine.Read
    }

    /** Ставится экраном: как услышать перебивание (сборка строки ленты). */
    @Volatile
    var hearing: Hearing? = null

    /** Ставится экраном: как обработать показание после перебивания. */
    @Volatile
    var onHeardLine: ((MicLine.Read) -> Unit)? = null

    /** Включён ли голос (настройка экрана; по умолчанию — включён). */
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    /** Включить/выключить голос; возвращает новое состояние. */
    fun toggle(context: Context): Boolean {
        val next = !enabled(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ON, next).apply()
        if (!next) stop("выключен")
        return next
    }

    /**
     * Правда для строки сборки (BuildSelfDescription): агент отвечает
     * вслух в приложении — включён и есть живой эшелон. Системный
     * проверяется по прошлой попытке (его открытие асинхронно и до 5 с,
     * стена его ждать не будет): не пробовали — строка встанет после
     * первого ответа.
     */
    fun wallOn(context: Context): Boolean {
        if (!enabled(context)) return false
        if (RuslanVoice.ready(context)) return true
        if (SystemVoice.engine(context) != null) {
            systemReady = true
            return true
        }
        return systemReady
    }

    /**
     * Прервать речь. [why] — кем (в строку прибора); null — просто отбой
     * без пометки (внутренние переключения).
     */
    fun stop(why: String?) {
        current?.on = true
        if (why != null) interruptedBy = why
    }

    /**
     * Озвучить закрытый ответ. Не блокирует: конвейер — два потока (синтез
     * впереди, звук за ним), вызов — с главного потока экрана. Идущая речь
     * обрывается: новый ответ важнее договаривания старого. Выбор эшелона
     * и загрузка модели — тоже в конвейере: первый ответ открывает 63 МБ
     * модели, и главный поток экрана столько ждать не должен.
     */
    fun say(answer: String, context: Context) {
        val app = context.applicationContext
        if (answer.isBlank()) return
        if (!enabled(app)) {
            lastMeter = null
            return
        }
        val zone = ProcessObjects.get(app).watchdog.zone
        refusal(zone.value)?.let { reason ->
            current?.on = true
            current = Cancel().apply { on = true }
            speaking = false
            lastMeter = Speech.meter(Speech.Said(null, 0, 0, 0.0, 0.0, null, reason))
            return
        }
        // Токен — у каждого ответа свой: прошлый конвейер, оставшись на
        // общем флаге, договорил бы старое поверх нового после сброса.
        current?.on = true
        val token = Cancel()
        current = token
        interruptedBy = null
        val phrases = Speech.phrases(answer)
        if (phrases.isEmpty()) return
        speaking = true
        Thread {
            val engine = pickEngine(app)
            if (engine == null) {
                if (current === token) {
                    speaking = false
                    lastMeter = Speech.meter(Speech.Said(null, 0, 0, 0.0, 0.0, null, whySilent(app)))
                }
                return@Thread
            }
            speak(app, engine, phrases, token, zone)
        }.start()
        listenWhileSpeaking(app, zone)
    }

    private fun refusal(zone: SafetyZone): String? =
        (AudioGate.of(zone, speaking = true) as? AudioGate.Decision.Refuse)?.reason

    /** Первый эшелон, за ним второй; null — молчим (причина [whySilent]). */
    private fun pickEngine(app: Context): Engines.TtsEngine? {
        RuslanVoice.engine(app)?.let { return it }
        SystemVoice.engine(app)?.let {
            systemReady = true
            return it
        }
        return null
    }

    /** Живой эшелон TTS для иных выходов; локальное включение голоса не меняет. */
    fun engine(context: Context): Engines.TtsEngine? = pickEngine(context.applicationContext)

    /** Почему оба эшелона молчат — слово в строку прибора. */
    private fun whySilent(app: Context): String {
        val ours = when {
            !VoiceStore.downloaded(app) -> "модель голоса не скачана"
            RuslanVoice.mountError.get() != null -> RuslanVoice.mountError.get()!!
            else -> "голос ruslan не готов"
        }
        val theirs = SystemVoice.whyNot() ?: "системный синтез тоже не готов"
        return "$ours; $theirs"
    }

    /** Конвейер: синтез вперёд на пару фраз, звук следом за ним. */
    private fun speak(
        app: Context,
        engine: Engines.TtsEngine,
        phrases: List<String>,
        token: Cancel,
        zone: StateFlow<SafetyZone>,
    ) {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val player = SpeechPlayer(audio)
        val queue = java.util.concurrent.ArrayBlockingQueue<Engines.Spoken>(3)
        val spokenCount = intArrayOf(0)
        val synthSeconds = doubleArrayOf(0.0)
        val audioSeconds = doubleArrayOf(0.0)

        val synth = Thread {
            for (phrase in phrases) {
                if (token.on) break
                val reason = refusal(zone.value)
                if (reason != null) {
                    interruptedBy = reason
                    token.on = true
                    break
                }
                val started = System.nanoTime()
                val spoken = engine.speak(phrase) {
                    if (token.on) {
                        true
                    } else {
                        refusal(zone.value)?.let {
                            interruptedBy = it
                            token.on = true
                        }
                        token.on
                    }
                }
                synthSeconds[0] += (System.nanoTime() - started) / 1e9
                if (spoken.reason != null) {
                    // «отменено» — не жалоба; всё остальное — движок молчит
                    // всерьёз: прозвучавшее договаривается, причина — в строку.
                    if (spoken.reason != "отменено") interruptedBy = interruptedBy ?: spoken.reason
                    break
                }
                try {
                    queue.put(spoken)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        synth.start()

        try {
            var opened = false
            while (true) {
                refusal(zone.value)?.let {
                    interruptedBy = it
                    token.on = true
                }
                if (token.on) break
                // Синтез кончился и очередь пуста — говорить больше нечего.
                if (!synth.isAlive && queue.isEmpty()) break
                val spoken = try {
                    queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                } catch (_: InterruptedException) {
                    break
                }
                if (spoken.sampleRate <= 0) {
                    // Движок выдал звук с битой частотой (наблюдалось на
                    // первом синтезе после старта модели): трек с нулём не
                    // открывается и раньше ронял приложение. Прозвучавшее
                    // договаривается, причина — в строку.
                    interruptedBy = interruptedBy ?:
                        "синтез ${engine.name} вернул ${spoken.sampleRate} Гц — аудиовыход не открыт"
                    break
                }
                if (!opened) {
                    player.start(spoken.sampleRate)
                    opened = true
                }
                player.play(spoken.samples)
                if (!token.on) spokenCount[0]++
                audioSeconds[0] += spoken.samples.size.toDouble() / spoken.sampleRate
            }
        } finally {
            player.release()
            if (current === token) {
                speaking = false
                lastMeter = Speech.meter(
                    Speech.Said(
                        engine = engine.name,
                        spokenPhrases = spokenCount[0],
                        totalPhrases = phrases.size,
                        synthSeconds = synthSeconds[0],
                        audioSeconds = audioSeconds[0],
                        interruptedBy = interruptedBy,
                        silentReason = null,
                    )
                )
            }
        }
    }

    // ------------------------------------------------ прерывание голосом

    /**
     * Слушать, пока говорит: в наушниках устойчивая речь (600 мс) гасит
     * голос, тишина (1,5 с) завершает запись строкой ленты «Слух с
     * экрана». Окно суда прибора — последние 1,2 с записи. Числа
     * объявленные (см. KDoc объекта). Уже идёт запись или нет наушников —
     * молча не слушает: кнопка и новый вопрос работают и так.
     */
    private fun listenWhileSpeaking(app: Context, zone: StateFlow<SafetyZone>) {
        if (refusal(zone.value) != null) return
        if (!hasHeadphones(app)) return
        if (MicRecorder.isRecording) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return
        if (MicRecorder.begin(app) != null) return
        Thread {
            var speechMs = 0
            var silenceMs = 0
            var triggered = false
            while (MicRecorder.isRecording && (speaking || triggered)) {
                if (refusal(zone.value) != null) {
                    MicRecorder.end()
                    return@Thread
                }
                Thread.sleep(300)
                val heard = MicRecorder.soFar(AudioKind.SAMPLE_RATE * 6 / 5) ?: break
                val kind = AudioKind.meter(heard.first, AudioKind.SAMPLE_RATE).kind
                if (!triggered) {
                    speechMs = if (kind == AudioKind.Kind.SPEECH) speechMs + 300 else 0
                    if (speechMs >= 600) {
                        triggered = true
                        stop("голос")
                    }
                } else {
                    silenceMs = if (kind == AudioKind.Kind.SPEECH) 0 else silenceMs + 300
                    if (silenceMs >= 1500) break
                }
            }
            val heard = MicRecorder.end()
            // Не перебивали речью — показывать нечего: молча убрать запись.
            if (!triggered || heard == null) return@Thread
            val read = hearing?.read(heard.first, heard.second) ?: return@Thread
            main.post { onHeardLine?.invoke(read) }
        }.start()
    }

    /** Хвост записи: последние ~1,2 с — окно суда прибора; null — короче полсекунды. */
    /** Есть ли наушники: закрытый звук — эху взяться не откуда. */
    fun hasHeadphones(app: Context): Boolean {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
    }

    /** Строка «Подробно»: показание последнего ответа или почему молчим. */
    fun line(context: Context): String {
        lastMeter?.let { return it }
        if (!enabled(context)) return "Голос: выключен"
        if (!VoiceStore.downloaded(context)) {
            val theirs = SystemVoice.whyNot()
            return "Голос: модель не скачана (${VoiceStore.totalBytes() / 1_000_000} МБ) — на подхвате " +
                (theirs ?: "системный синтез")
        }
        return "Голос: готов — ruslan"
    }
}
