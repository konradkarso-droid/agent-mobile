package com.uroboros.gate.link

import android.content.Context
import com.uroboros.audio.Heard
import com.uroboros.audio.android.LrclibHttp
import com.uroboros.audio.android.OpusMediaCodec
import com.uroboros.audio.android.SpeechOnPhone
import com.uroboros.gate.GateBotApi
import com.uroboros.project.ProjectInquiry
import com.uroboros.gate.GateClock
import com.uroboros.gate.GateIntake
import com.uroboros.gate.GatePost
import com.uroboros.gate.GateTelegram
import com.uroboros.gate.store.GateDatabase
import com.uroboros.gate.store.GateKeystoreOpener
import com.uroboros.gate.store.GateKeystoreSigner
import com.uroboros.gate.store.GateStore
import com.uroboros.gate.store.GateTokenStore
import com.uroboros.documents.ChatDocumentStore
import com.uroboros.documents.ChatDocuments
import com.uroboros.documents.DocumentText
import com.uroboros.memory.EmergencyStop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Канал врат через телеграм: опрос бота агента, приём форм, отправка.
 * Живёт в службе агента ([com.uroboros.AgentService]) — опрос идёт, только пока
 * она жива; своего будильника нет.
 *
 * ПОЧЕМУ БОТ ИЗ ПРОЦЕССА, А НЕ КЛИЕНТ TELEGRAM. Bot API — обычный HTTPS:
 * ни приложения Telegram, ни его библиотеки на телефоне агента для этого не
 * нужно. Тяжёлое приложение рядом вытеснило бы модель агента из памяти, а
 * здесь сеть берёт килобайты.
 *
 * ОПРОС ДЛИННЫЙ ([GateBotApi.POLL_SECONDS]): одна открытая связь, сервер
 * отвечает, когда пришло что-то, или по сроку. Сбой связи — пауза 30 с. Сервер может назначить более долгую паузу. Ответ 409 — тревога: этим токеном опрашивает
 * кто-то ещё (двойник с украденным токеном или прежний опрос после перезапуска
 * — отличить нельзя, строка говорит оба). 401 — токен не принят: опрос ждёт
 * другого токена.
 *
 * СДВИГ ОПРОСА — в настройках врат, а не в базе: потерянный сдвиг значит, что
 * телеграм пришлёт непрочитанное ещё раз, а повторы врата ловят по номерам в
 * базе. Сдвиг пишется после разбора обновления, а не до: упал разбор — то же
 * придёт снова, лишнее отсеется.
 *
 * ПРИНЯТОЕ ВРАТАМИ — ТОЛЬКО СТРОКАМИ ([lines]), в памяти процесса: пакеты не
 * идут ни в память агента, ни модели. Сообщение без файла — не пакет, а слова
 * чата: их ведёт [ChatLink] (лента чата, память, ответ).
 *
 * АВАРИЙНЫЙ СТОП останавливает опрос и отправку: стоп только запрещает.
 *
 * ЧЕГО НЕ УМЕЕТ: служба убита — не опрашивает (телеграм держит
 * недоставленное сутки, остальное закрывает повтор отправителя); первое
 * письмо собеседнику — только по имени пользователя (`@имя`), по номеру не
 * пробовал; имя ↔ номер помнит только в памяти процесса ([names]).
 */
object GateLink {

    /** Объявленное число, не подобранное: строк на экране врат. */
    const val MAX_LINES = 50

    /** Как часто убирать базу врат ([GateStore.cleanup]). Объявленное число. */
    private const val CLEANUP_EVERY_MS = 6 * 60 * 60_000L

    private val _status = MutableStateFlow(listOf("Телеграм: не опрашиваю — служба агента не запущена"))

    /** Состояние канала: опрос, мой бот, мои ключи, база. */
    val status: StateFlow<List<String>> get() = _status

    private val _idle = MutableStateFlow(true)

    /**
     * Опрос не идёт: цикл стоит на стопе, без токена или служба не запущена.
     * Выставляется в тех ветках, где опроса не будет, и снимается перед
     * опросом. Переезд ждёт его после стопа ([com.uroboros.move.MoveRunner]):
     * сообщение, принятое уже после снимка, на новый телефон бы не попало.
     */
    val idle: StateFlow<Boolean> get() = _idle

    private val _lines = MutableStateFlow<List<String>>(emptyList())

    /** Последние события: пришло, ушло, отказы, тревоги. Новые — сверху. */
    val lines: StateFlow<List<String>> get() = _lines

    /** Имя пользователя → номер, как их видел канал. Только память процесса. */
    private val names = ConcurrentHashMap<String, Long>()

    private class Session(
        val token: String,
        val http: TgHttp,
        val me: GateBotApi.Me,
        val store: GateStore,
        val post: GatePost,
        /** Строки о себе: бот, ключи, база — база считается заново при каждом показе. */
        val head: () -> List<String>,
    )

    @Volatile
    private var session: Session? = null

    private var job: Job? = null

    /** Запустить опрос в области службы [scope]; уже идёт — ничего. */
    @Synchronized
    fun start(context: Context, scope: CoroutineScope) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        ChatLink.start(app, scope)
        job = scope.launch(Dispatchers.IO) {
            try {
                loop(app)
            } finally {
                session = null
                _idle.value = true
                _status.value = listOf("Телеграм: не опрашиваю — служба агента остановлена")
            }
        }
    }

    private fun clock(ms: Long) = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(ms))

    private fun day(ms: Long) = SimpleDateFormat("dd.MM.yyyy", Locale.ROOT).format(Date(ms))

    /** Строка события на экран врат (новые сверху). Зовут канал и слова чата ([ChatLink]). */
    fun note(vararg ls: String?) {
        val add = ls.filterNotNull().map { "${clock(System.currentTimeMillis())} $it" }
        if (add.isEmpty()) return
        synchronized(this) { _lines.value = (add.reversed() + _lines.value).take(MAX_LINES) }
    }

    private fun status(s: Session?, line: String) {
        val head = s?.let { runCatching { it.head() }.getOrElse { e -> listOf("Врата: база не читается — ${e.javaClass.simpleName}") } }
        _status.value = listOf(line) + (head ?: emptyList())
    }

    private suspend fun loop(app: Context) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var refusedToken: String? = null
        var cleanedAt = 0L
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            if (EmergencyStop.isActive()) {
                _idle.value = true
                status(session, "Телеграм: не опрашиваю — аварийный стоп")
                delay(10_000)
                continue
            }
            val token = try {
                GateTokenStore.read(app)
            } catch (e: Exception) {
                _idle.value = true
                status(null, "Телеграм: не опрашиваю — токен не читается: ${e.javaClass.simpleName}")
                delay(60_000)
                continue
            }
            if (token == null) {
                _idle.value = true
                session = null
                status(null, "Телеграм: не опрашиваю — нет токена (ввести — кнопка «Токен» вверху справа)")
                delay(5_000)
                continue
            }
            if (token == refusedToken) {
                _idle.value = true
                status(null, "Телеграм: не опрашиваю — токен не принят телеграмом; введите другой")
                delay(5_000)
                continue
            }
            _idle.value = false
            val held = session
            val s: Session = if (held != null && held.token == token) held else {
                val opened = try {
                    open(app, token, prefs)
                } catch (e: ServerPause) {
                    status(null, "Телеграм: повтор через ${e.ms / 1000} с")
                    delay(e.ms)
                    continue
                } catch (e: Refused401) {
                    refusedToken = token
                    note("Телеграм: токен не принят — ${e.message}")
                    continue
                } catch (e: Exception) {
                    status(null, "Телеграм: не опрашиваю — ${GateBotApi.scrub(e.message ?: e.javaClass.simpleName, token)}; " +
                        "снова через ${GateBotApi.PAUSE_FIRST_MS / 1000} с")
                    delay(GateBotApi.PAUSE_FIRST_MS)
                    continue
                }
                session = opened
                cleanedAt = 0L
                ChatLink.knowMe(app, opened.me)
                opened
            }
            val now = System.currentTimeMillis()
            if (now - cleanedAt >= CLEANUP_EVERY_MS) {
                runCatching { s.store.cleanup(now) }
                cleanedAt = now
            }
            for (send in runCatching { s.post.due() }.getOrDefault(emptyList())) deliver(s, send)

            val pendingKey = "pending_update_${s.me.id}"
            val pending = prefs.getString(pendingKey, null)
            if (pending != null) {
                try {
                    val update = GateBotApi.updates(listOf(com.uroboros.gate.TgJson.parse(pending))).single()
                    update.message?.let { handle(app, s, it) }
                    check(prefs.edit().remove(pendingKey).commit())
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    note("Врата: отложен повтор приёма — ${failure.javaClass.simpleName}")
                    delay(GateBotApi.PAUSE_FIRST_MS)
                }
                continue
            }
            val offset = prefs.getLong(offsetKey(s.me.id), -1L).takeIf { it >= 0 }
            val reply = try {
                s.http.call(GateBotApi.updatesUrl(token, offset), readTimeoutMs = (GateBotApi.POLL_SECONDS + 20) * 1000)
            } catch (e: IOException) {
                status(s, "Телеграм: нет связи — ${e.message}; снова через ${GateBotApi.PAUSE_FIRST_MS / 1000} с")
                delay(GateBotApi.PAUSE_FIRST_MS)
                continue
            }
            when (reply) {
                is GateBotApi.Reply.Error -> {
                    when (reply.code) {
                        409 -> note("Телеграм: тревога — этим ботом опрашивает кто-то ещё (ответ 409; возможно, перезапуск)")
                        401 -> {
                            refusedToken = token
                            session = null
                            note("Телеграм: токен не принят — ${reply.description}")
                            continue
                        }
                        else -> note("Телеграм: ошибка ${reply.code} — ${GateBotApi.scrub(reply.description, token)}")
                    }
                    status(s, "Телеграм: опрос не удался (${reply.code}); снова через ${reply.pauseMs / 1000} с")
                    delay(reply.pauseMs)
                }
                is GateBotApi.Reply.Ok -> {
                    status(s, "Телеграм: опрос идёт, последний ответ сервера ${clock(System.currentTimeMillis())}")
                    for (item in com.uroboros.gate.TgJson.list(reply.result).orEmpty()) {
                        val raw = com.uroboros.gate.TgJson.obj(item) ?: continue
                        val id = com.uroboros.gate.TgJson.long(raw["update_id"]) ?: continue
                        val saved = prefs.edit().putString(pendingKey, org.json.JSONObject(raw).toString())
                            .putLong(offsetKey(s.me.id), id + 1).commit()
                        if (!saved) {
                            note("Врата: не удалось сохранить входящее сообщение")
                            delay(GateBotApi.PAUSE_FIRST_MS)
                            break
                        }
                        try {
                            GateBotApi.updates(listOf(raw)).single().message?.let { handle(app, s, it) }
                            check(prefs.edit().remove(pendingKey).commit())
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            note("Врата: отложен повтор приёма — ${failure.javaClass.simpleName}")
                            delay(GateBotApi.PAUSE_FIRST_MS)
                            break
                        }
                    }
                }
            }
        }
    }

    private class ServerPause(val ms: Long) : IOException()

    private class Refused401(message: String) : Exception(message)

    /** Открыть канал по токену: кто я (`getMe`), база, ключи, почта. */
    private fun open(app: Context, token: String, prefs: android.content.SharedPreferences): Session {
        val http = TgHttp(token)
        val me = when (val r = http.call(GateBotApi.methodUrl(token, "getMe"))) {
            is GateBotApi.Reply.Error -> when {
                r.code == 401 -> throw Refused401(r.description)
                r.retryAfterSeconds != null -> throw ServerPause(r.pauseMs)
                else -> throw IOException("getMe: ${r.code} ${r.description}")
            }
            is GateBotApi.Reply.Ok -> GateBotApi.me(r.result) ?: throw IOException("getMe: ответ без номера")
        }
        val meKey = GateTelegram.userKey(me.id)
        val before = prefs.getLong(LAST_ME, 0L)
        if (before != 0L && before != me.id) {
            note("Телеграм: другой бот — был ${GateTelegram.userKey(before).id}, стал ${meKey.id}; для собеседников это новый агент")
        }
        prefs.edit().putLong(LAST_ME, me.id).apply()
        val store = try {
            GateStore(GateDatabase.getInstance(app), meKey).also { it.meterLine() }
        } catch (e: Exception) {
            throw IOException("Врата: база не открылась — ${e.javaClass.simpleName}: ${e.message}")
        }
        val signer = GateKeystoreSigner.openOrCreate()
        val opener = GateKeystoreOpener.openOrCreate(app)
        val intake = GateIntake(meKey, numbers = store.numbers, keys = store::signKeys, opener = opener)
        val post = GatePost(meKey, intake, store, signer, opener.publicKey, now = System::currentTimeMillis)
        val bot = "Телеграм: бот ${me.username?.let { "@$it" } ?: "без имени"} (${meKey.id})"
        val keys = listOf(signer.meterLine(::day), opener.meterLine(::day))
        val head = { listOf(bot) + keys + store.meterLine() }
        return Session(token, http, me, store, post, head)
    }

    private suspend fun handle(app: Context, s: Session, m: GateBotApi.Message) {
        val fromUsername = m.fromUsername
        if (m.fromId != null && fromUsername != null) names[fromUsername.lowercase(Locale.ROOT)] = m.fromId
        GateClock.selfCheck(m.dateSec * 1000, System.currentTimeMillis(), GateTelegram.SERVER)?.let { note(it) }
        val doc = m.doc
        if (doc != null || m.voice != null || m.audio != null) {
            if (EmergencyStop.isActive() || com.uroboros.move.MoveState.holdReason(app) != null) {
                note("Вложение не скачано — работа с файлами остановлена")
                return
            }
            // Бот может впервые представиться. Даже файл с расширением txt
            // здесь идёт только во Врата, без перехода к документам при отказе.
            if (m.fromIsBot) {
                if (doc != null && m.fromId != s.me.id && GateBotApi.needsFile(m))
                    receiveForm(s, m, doc)
                else note("Вложение не скачано — вне условий протокола Врат")
                return
            }
            val ownerId = if (m.privateChat) ChatPrefs.owner(app)?.key?.let { GateTelegram.userId(it) } else null
            val refusal = GateBotApi.attachmentRefusal(m, s.me, ownerId)
            if (refusal != null) {
                // Не связываем подпись пропущенного файла с прошлым документом чата.
                note("Вложение не скачано — $refusal")
                return
            }
        }
        if (doc == null) {
            // Звук без подписи слова чата не берут (gate.TgWords — «не текст»),
            // и ход тонул целиком. Строку ленте собирают приборы по байтам
            // (audio.Heard): измеренное, не заявленное — длительность
            // голосового, теги музыки и слова записи при «речь» (п. 5 плана,
            // whisper_lib).
            val sound = m.voice ?: m.audio
            if (sound != null) {
                heardSound(app, s, m, sound)
                return
            }
            val inquiry = ProjectInquiry.inline(m.text.orEmpty())
            if (inquiry != null) {
                val grant = ChatPrefs.consent(app)?.id ?: return
                ChatLink.projectQuestion(app, m, s.me, inquiry, grant)
            } else ChatLink.heard(app, m, s.me, originalText = true)
            return
        }
        val name = doc.name
        // Код берём только с вопросом в подписи. Никакого подбора по
        // последнему документу чата и никаких записей в его хранилище.
        val header = m.text.orEmpty()
        val codeFile = ProjectInquiry.sourceExtension(name) != null
        val inspect = (codeFile || name?.endsWith(".txt", true) == true) && ProjectInquiry.targets(header) != null
        if (name == null || (!inspect && ChatDocuments.format(name) == null)) {
            note("Вложение не скачано — для чата поддерживаются TXT и DOCX, для вопроса о коде также KT и PY")
            return
        }
        val grant = if (inspect) ChatPrefs.consent(app)?.id ?: return else null
        if (inspect && (m.forwarded || m.messageId <= 0 || activeBotId() != s.me.id)) return
        val documentKey = ChatDocuments.scope(s.me.id, m.chatId, m.threadId.takeIf { m.topicMessage })
        try {
            val limit = if (codeFile) ProjectInquiry.MAX_BYTES else DocumentText.MAX_BYTES
            require((doc.size ?: 0) <= limit) { "Файл слишком велик" }
            val contents = fetch(s, doc.fileId, limit)
            require(com.uroboros.gate.GateWire.formOf(contents) == null) { "Форма Врат не является документом чата" }
            check(!EmergencyStop.isActive() && com.uroboros.move.MoveState.holdReason(app) == null) { "Работа с файлами остановлена" }
            if (grant != null) {
                if (activeBotId() != s.me.id || ChatPrefs.consent(app)?.id != grant) return
                val code = if (codeFile) contents.decodeToString(throwOnInvalidSequence = true)
                    else ChatDocuments.read(name, contents).text
                val inquiry = ProjectInquiry.attachment(header, name, code)
                if (inquiry != null) {
                    ChatLink.projectQuestion(app, m, s.me, inquiry, grant)
                    return
                }
            }
            if (codeFile) return
            ChatDocumentStore.attach(app, documentKey, name, contents, "tg:user:${m.fromId}", m.messageId)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            note("Документ не принят: ${GateBotApi.scrub(e.message.orEmpty(), s.token)}")
            return
        }
        note("Документ принят: $name")
        val documentText = ChatDocumentStore.latest(app, documentKey)?.optString("text") ?: ""
        val text = m.text?.takeIf { it.isNotBlank() }
            ?: "[Приложен документ «$name», ${documentText.length} знаков]"
        ChatLink.heard(app, m.copy(doc = null, text = text), s.me, originalText = false)
    }

    private fun receiveForm(s: Session, m: GateBotApi.Message, doc: GateBotApi.Doc) {
        val file = try {
            fetch(s, doc.fileId, KONVERT_LIMITS.maxBytes)
        } catch (e: IOException) {
            note("Врата: файл не скачан — ${GateBotApi.scrub(e.message.orEmpty(), s.token)}")
            return
        }
        when (val inc = GateTelegram.incoming(m.toTg(file))) {
            is GateTelegram.Incoming.NotGate -> note(inc.words)
            is GateTelegram.Incoming.Gate -> {
                val got = try {
                    s.post.receive(inc)
                } catch (e: Exception) {
                    note("Врата: приём сорвался — ${e.javaClass.simpleName}: ${e.message}")
                    return
                }
                note(*got.lines.toTypedArray())
                got.reply?.let { deliver(s, it, chat = m.chatId.toString()) }
            }
        }
    }

    /**
     * Звуковое вложение (голосовое или аудио): скачать в пределах
     * [GateTelegram.SOUND_MAX_BYTES], померить приборами (audio.Heard) и пустить в ленту строкой —
     * тем же порядком, что документ без подписи (ARCHITECTURE.md §5: тихих
     * потерь не бывает). У голосового строка несёт и вердикт слуха, и при
     * «речь» — слова записи: декод — платформенный шов (audio.android.OpusMediaCodec),
     * слова — выбранный распознаватель (audio.android.SpeechOnPhone), черты —
     * из прибора. Вид решает слух ДО слов: на музыке и тишине слов не
     * спрашивают (whisper сочиняет — живая проверка, docs/checklist).
     * Распознавание долго: опрос врат стоит, пока читаются слова, — врата
     * слушают, как человек, а не бросают запись на полпути. Подпись, если
     * человек оставил её при записи, идёт следом за строкой приборов —
     * его слова не тонут.
     */
    private suspend fun heardSound(app: Context, s: Session, m: GateBotApi.Message, sound: GateBotApi.Doc) {
        val kind = if (m.voice != null) "Голосовое" else "Аудио"
        if (!GateTelegram.worthFetching(sound.size, GateTelegram.SOUND_LIMITS)) {
            note("$kind не принято: ${sound.size} Б больше предела звука (${GateTelegram.SOUND_MAX_BYTES} Б)")
            return
        }
        val bytes = try {
            fetch(s, sound.fileId, GateTelegram.SOUND_MAX_BYTES)
        } catch (e: IOException) {
            note("$kind не принято: ${GateBotApi.scrub(e.message.orEmpty(), s.token)}")
            return
        }
        val measured = if (m.voice != null) {
            Heard.voiceLine(bytes, OpusMediaCodec, SpeechOnPhone.asr(app))
        } else {
            // Музыка: теги — прибор; текст песни — LRCLIB по шву (п. 6
            // плана): слова трека — те же слова записи, что у голосового.
            Heard.audioLine(bytes, LrclibHttp)
        }
        val text = if (m.text.isNullOrBlank()) measured else "$measured\n${m.text}"
        // Экран врат — сводка, лента — весь текст: слова не заливают экран
        // врат целиком (полный текст идёт в ленту и память выше).
        // Причина молчания движка стоит в конце строки: срез по 120 знакам её отрезал.
        val brief = if (measured.length > 320) measured.take(320) + "…" else measured
        note("$kind принято: ${brief.removePrefix("[").removeSuffix("]")}")
        ChatLink.heard(
            app, m.copy(doc = null, audio = null, text = text), s.me, originalText = false,
        )
    }

    private fun fetch(s: Session, fileId: String, limit: Int): ByteArray {
        val path = when (val r = s.http.call(GateBotApi.getFileUrl(s.token, fileId))) {
            is GateBotApi.Reply.Error -> throw IOException("getFile: ${r.code} ${GateBotApi.scrub(r.description, s.token)}")
            is GateBotApi.Reply.Ok -> GateBotApi.filePath(r.result) ?: throw IOException("getFile: без пути")
        }
        return s.http.download(path, limit)
    }

    private val KONVERT_LIMITS = GateIntake.Limits.DECLARED.let { it.copy(maxBytes = it.maxKonvertBytes) }

    /**
     * Отправить [send] в чат [chat] (по умолчанию — личка собеседника по его
     * номеру). Итог — строка и, если всё ушло, номер чата из ответа канала.
     */
    private fun deliver(s: Session, send: GatePost.Send, chat: String? = null): Long? {
        val to = chat ?: send.to?.let { GateTelegram.userId(it) }?.toString()
        if (to == null) {
            note("Не отправлено: не знаю номера ${send.to?.id ?: "собеседника"}")
            return null
        }
        var chatId: Long? = null
        for (form in send.forms) {
            val r = try {
                s.http.sendDocument(to, GateBotApi.fileNameOf(form), form)
            } catch (e: IOException) {
                note("Не отправлено ($to): ${e.message}")
                return null
            }
            when (r) {
                is GateBotApi.Reply.Error -> {
                    note("Не отправлено ($to): ${r.code} ${GateBotApi.scrub(r.description, s.token)}")
                    return null
                }
                is GateBotApi.Reply.Ok -> chatId = GateBotApi.sentChatId(r.result) ?: chatId
            }
        }
        val now = System.currentTimeMillis()
        val peer = send.to ?: chatId?.let { GateTelegram.userKey(it) }
        s.post.delivered(send, now, peer)
        note(*send.lines.toTypedArray())
        val what = send.forms.joinToString(", ") { GateBotApi.fileNameOf(it).removeSuffix(".txt") }
        note("Ушло в канал (${peer?.id ?: to}): $what — это ещё не «принял»")
        return chatId
    }

    /** Итог отправки: номер ушедшего сообщения или причина, почему не ушло. */
    class TextSent(val messageId: Long?, val failure: String?)

    /**
     * Текст [text] в чат [chatId] ответом на [replyTo], в ветку [thread]. Зовёт
     * только [ChatLink] — после ворот действий. Блокирует поток. Причина
     * отказа — без токена.
     */
    fun sendText(
        chatId: Long, text: String, replyTo: Long?, thread: Long?, disablePreview: Boolean = false,
        botId: Long? = null, file: Pair<String, ByteArray>? = null, quoteStart: Int? = null,
    ): TextSent {
        val s = ready() ?: return TextSent(null, "канал не готов (нет токена, нет службы или аварийный стоп)")
        if (botId != null && s.me.id != botId) return TextSent(null, "бот изменился")
        val r = try {
            if (file != null) s.http.sendDocument(chatId.toString(), file.first, file.second, replyTo, thread)
            else s.http.sendMessage(chatId, text, replyTo, thread, disablePreview, quoteStart)
        } catch (e: IOException) {
            return TextSent(null, e.message ?: "сеть")
        } catch (e: IllegalArgumentException) {
            return TextSent(null, e.message ?: "текст не годится")
        }
        return when (r) {
            is GateBotApi.Reply.Error -> TextSent(null, "${r.code} ${GateBotApi.scrub(r.description, s.token)}")
            is GateBotApi.Reply.Ok -> TextSent(GateBotApi.sentMessageId(r.result), null)
        }
    }

    /** Голосовое Ogg/Opus в чат; зовёт только ChatLink после успешного текста. */
    fun sendVoice(
        chatId: Long, bytes: ByteArray, replyTo: Long?, thread: Long?, botId: Long? = null,
    ): TextSent {
        val s = ready() ?: return TextSent(null, "канал не готов (нет токена, нет службы или аварийный стоп)")
        if (botId != null && s.me.id != botId) return TextSent(null, "бот изменился")
        val reply = try {
            s.http.sendVoice(chatId.toString(), bytes, replyTo, thread)
        } catch (e: IOException) {
            return TextSent(null, e.message ?: "сеть")
        } catch (e: IllegalArgumentException) {
            return TextSent(null, e.message ?: "голос не годится")
        }
        return when (reply) {
            is GateBotApi.Reply.Error -> TextSent(null, "${reply.code} ${GateBotApi.scrub(reply.description, s.token)}")
            is GateBotApi.Reply.Ok -> TextSent(GateBotApi.sentMessageId(reply.result), null)
        }
    }

    // --- Действия владельца с экрана врат ---

    private fun ready(): Session? = session.takeIf { !EmergencyStop.isActive() }

    internal fun activeBotId(): Long? = ready()?.me?.id

    /** Познакомиться: моя карточка по имени пользователя [username]. Блокирует поток. */
    fun introduce(username: String) {
        val s = ready() ?: return note("Не отправлено: канал не готов (нет токена, нет службы или аварийный стоп)")
        val name = username.trim().removePrefix("@")
        if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' }) return note("Не отправлено: «$username» — не имя пользователя")
        val chatId = deliver(s, s.post.card(null), chat = "@$name") ?: return
        names[name.lowercase(Locale.ROOT)] = chatId
    }

    /** Пробный пакет слов [words] агенту [to] (`@имя`, номер или `tg:user:номер`). Блокирует поток. */
    fun sendWords(to: String, words: String) {
        val s = ready() ?: return note("Не отправлено: канал не готов (нет токена, нет службы или аварийный стоп)")
        if (words.isBlank()) return note("Не отправлено: слова пустые")
        val t = to.trim()
        val id = when {
            t.startsWith("@") -> names[t.removePrefix("@").lowercase(Locale.ROOT)]
                ?: return note("Не отправлено: номер $t не известен — сначала «Познакомиться»")
            t.startsWith("tg:user:") -> t.removePrefix("tg:user:").toLongOrNull()
            else -> t.toLongOrNull()
        } ?: return note("Не отправлено: «$to» — не @имя и не номер")
        deliver(s, s.post.words(GateTelegram.userKey(id), words.trim()))
    }

    private const val PREFS = "uroboros_gate_link"
    private const val LAST_ME = "last_me"

    private fun offsetKey(meId: Long) = "offset_$meId"
}
