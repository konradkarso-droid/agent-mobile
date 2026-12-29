package com.uroboros.gate.link

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.uroboros.AgentService
import com.uroboros.ProcessObjects
import com.uroboros.access.PresenceLock
import com.uroboros.gate.GateBotApi
import com.uroboros.gate.GateTelegram
import com.uroboros.memory.nav.PersonKey
import com.uroboros.gate.store.GateTokenStore
import com.uroboros.memory.EmergencyStop
import com.uroboros.move.MoveCode
import com.uroboros.move.MoveRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Экран врат: состояние канала, последние события, токен бота и пробные
 * отправки. Открывается долгим нажатием на «Подробно» на главном экране.
 *
 * ЗА СВОИМ ЗАМКОМ ([PresenceLock]), как главный экран: здесь вводится токен —
 * весь бот, — и отсюда агент пишет другим агентам.
 *
 * РАСКЛАДКА ДЛЯ ЛЕВШИ: главные действия («Послать», «Познакомиться») внизу
 * слева; «Ключи», «Отвечать», «Первым», «Мой тг», «Имена» — вверху справа: это решения
 * владельца о канале ([ChatPrefs]), их нельзя нажать случайно. Там же
 * «Принять агента» и «Переехать» — переезд на другой телефон ([com.uroboros.move.Move]).
 *
 * ЧЕГО НЕ УМЕЕТ: подтверждений владельца (доверенность, знакомство, новый ключ
 * подписи) нет; «Мой тг» предлагает только тех, кто уже писал боту в личку;
 * принятое показывает только до перезапуска ([GateLink.lines]).
 */
class GateActivity : AppCompatActivity() {

    private lateinit var lock: PresenceLock
    private lateinit var statusView: TextView
    private lateinit var linesView: TextView
    private lateinit var moveRow: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lock = PresenceLock(this) {
            EmergencyStop.triggerManual("Остановлено вручную кнопкой на экране врат.")
            AgentService.stop(applicationContext)
        }
        setContentView(build())
        lifecycleScope.launch {
            combine(GateLink.status, ChatLink.status, GateLink.lines, MoveRunner.view) { s, w, l, m -> listOf(s, w, l, m) }.collect { (s, w, l, m) ->
                statusView.text = (m + s + w).joinToString("\n")
                linesView.text = if (l.isEmpty()) "Событий пока нет." else l.joinToString("\n")
            }
        }
        lifecycleScope.launch {
            MoveRunner.running.collect { running ->
                moveRow.removeAllViews()
                if (running) {
                    moveRow.addView(moveButton("Прервать переезд") { MoveRunner.cancel() })
                } else {
                    moveRow.addView(moveButton("Принять агента") { MoveRunner.receive(this@GateActivity) })
                    moveRow.addView(moveButton("Переехать") { moveDialog() })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lock.onScreenShown()
        // Опрос живёт в службе; экран на виду — Android разрешает её поднять.
        AgentService.live(applicationContext)
    }

    override fun onStop() {
        super.onStop()
        lock.onScreenLeft()
    }

    override fun onDestroy() {
        lock.release()
        super.onDestroy()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(size: Float, mono: Boolean = false) = TextView(this).apply {
        setTextColor(Color.parseColor("#123540"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextIsSelectable(true)
        if (mono) typeface = Typeface.MONOSPACE
    }

    private fun build(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        fun topButton(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        val top = LinearLayout(this).apply { gravity = Gravity.END }
        top.addView(topButton("Первым") {
            AlertDialog.Builder(this).setTitle("Писать первым")
                .setItems(arrayOf("Владельцу в личку", "В группы по обсуждению")) { _, which ->
                    if (which == 0) firstDialog() else groupDialog()
                }.show()
        })
        top.addView(topButton("Отвечать") { consentDialog() })
        top.addView(topButton("Ключи") { tokenDialog() })
        root.addView(top)
        val top2 = LinearLayout(this).apply { gravity = Gravity.END }
        top2.addView(topButton("Ссылки") { groupLinksDialog() })
        top2.addView(topButton("Имена") { namesDialog() })
        top2.addView(topButton("Мой тг") { ownerDialog() })
        root.addView(top2)
        moveRow = LinearLayout(this).apply { gravity = Gravity.END }
        root.addView(moveRow)

        statusView = text(13f)
        linesView = text(12f, mono = true).apply { setPadding(0, dp(8), 0, 0) }
        val scroll = ScrollView(this).apply {
            addView(LinearLayout(this@GateActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(statusView)
                addView(linesView)
            })
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val to = EditText(this).apply {
            hint = "кому: @имя_бота или номер"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
        }
        val words = EditText(this).apply {
            hint = "слова пробного пакета"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        root.addView(to)
        root.addView(words)

        val actions = LinearLayout(this).apply { gravity = Gravity.START }
        actions.addView(Button(this).apply {
            text = "Послать"
            isAllCaps = false
            setOnClickListener {
                val t = to.text.toString()
                val w = words.text.toString()
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { GateLink.sendWords(t, w) }
                    words.setText("")
                }
            }
        })
        actions.addView(Button(this).apply {
            text = "Познакомиться"
            isAllCaps = false
            setOnClickListener {
                val t = to.text.toString()
                lifecycleScope.launch { withContext(Dispatchers.IO) { GateLink.introduce(t) } }
            }
        })
        root.addView(actions)
        return root
    }

    /**
     * Согласие агенту отвечать в телеграме — без срока ([com.uroboros.memory.StandingConsent]).
     * Здесь и только здесь оно даётся и снимается.
     */
    private fun consentDialog() {
        val held = ChatPrefs.consent(this)
        val b = AlertDialog.Builder(this).setTitle("Ответы в телеграме")
        if (held == null) {
            b.setMessage(
                "Разрешить агенту отвечать в телеграме? Разрешение без срока — до «Снять» здесь же или аварийного стопа. " +
                    "Он отвечает обращённым к нему. Память вспоминает по границе: вам в личке («Мой тг») — всю, " +
                    "другому собеседнику — только сказанное им самим, группе — только сказанное в ней. " +
                    "Каждое сообщение — в журнале действий."
            )
                .setPositiveButton("Разрешить") { _, _ -> ChatPrefs.grantConsent(this); ChatLink.refresh(this) }
                .setNegativeButton("Отмена", null)
        } else {
            b.setMessage("Разрешено без срока. Снятие также отключит первые сообщения владельцу и вопросы группам.")
                .setNeutralButton("Снять") { _, _ -> ChatPrefs.revokeConsent(this); ChatLink.refresh(this) }
                .setNegativeButton("Отмена", null)
        }
        b.show()
    }

    /**
     * Отдельное разрешение открывать ссылки в группах телеграма. От согласия
     * отвечать не зависит: снимается и даётся только здесь. Ссылки в чате
     * приложения и в личке владельца это окно не трогает — они разрешены
     * всегда; чужие лички запрещены всегда.
     */
    private fun groupLinksDialog() {
        val held = ChatPrefs.groupLinks(this)
        val b = AlertDialog.Builder(this).setTitle("Ссылки в группах")
        if (held == null) {
            b.setMessage(
                "Разрешить агенту открывать ссылки из сообщений в группах телеграма? " +
                    "Разрешение без срока — до «Снять» здесь же или аварийного стопа. " +
                    "Открываются ссылки только в сообщениях, адресованных агенту, по одной на сообщение. " +
                    "Каждое открытие — в журнале действий. " +
                    "Сторонние проекты GitHub по ссылке разбираются только в группе по упоминанию или прямому ответу. " +
                    "До четырёх исходников Kotlin за один вопрос, без запуска. В чужих личках ссылки не открываются."
            )
                .setPositiveButton("Разрешить") { _, _ -> ChatPrefs.grantGroupLinks(this); ChatLink.refresh(this) }
                .setNegativeButton("Отмена", null)
        } else {
            b.setMessage("Разрешено без срока. Снять — здесь или аварийным стопом.")
                .setNeutralButton("Снять") { _, _ -> ChatPrefs.revokeGroupLinks(this); ChatLink.refresh(this) }
                .setNegativeButton("Отмена", null)
        }
        b.show()
    }

    private fun firstInfo(bot: Long) =
        "Когда агент сам заговорит в приложении, бот №$bot пришлёт полный текст в эту личку. " +
            "В тексте могут быть сведения из памяти. Только новые сообщения, до отключения. " +
            "Чтобы агент учёл ваш ответ, в Telegram нажмите «Ответить» на этом сообщении."

    private fun enableFirst(owner: Long, bot: Long) {
        if (!ChatPrefs.grantFirst(this, owner, bot)) {
            GateLink.note("Не включено — проверьте бота, «Мой тг» и «Отвечать».")
        }
        ChatLink.refresh(this)
    }

    private fun groupDialog() {
        val choices = ChatLink.groupChoices(this)
        val selected = ChatPrefs.selected(this)
        val dialog = AlertDialog.Builder(this).setTitle("Вопросы по обсуждению")
            .setNegativeButton("Закрыть", null)
        if (choices.isEmpty()) dialog.setMessage("Дождитесь сообщения из нужной группы. Для выбора ветки откройте это меню снова.")
        else dialog.setItems(choices.map { (route, label) ->
            (if (route in selected) "✓ " else "○ ") + label
        }.toTypedArray()) { _, index ->
            val route = choices.keys.elementAt(index)
            val enable = route !in selected
            val note = if (enable) {
                "Александр сможет первым задать короткий вопрос, если двое обсуждают одну проблему и беседа затихла на пять минут. Даже если его не спрашивали. " +
                    "Только новые сообщения этой ветки, без имён, цитат и личной памяти. " +
                    "Не чаще раза в сутки и только после ответа на прошлый вопрос. " +
                    "Нужны «Отвечать» и видимость общего разговора для бота. До отключения."
            } else "Больше не начинать обсуждение в этой ветке. Обычные ответы сохранятся."
            AlertDialog.Builder(this).setTitle(if (enable) "Разрешить вопрос?" else "Отключить вопросы?")
                .setMessage("${choices[route]}\n\n$note")
                .setNegativeButton("Отмена", null)
                .setPositiveButton(if (enable) "Разрешить" else "Отключить") { _, _ ->
                    if (lock.isUnlocked && (!enable || !EmergencyStop.isActive()) &&
                        ChatPrefs.setDiscussion(this, route, enable)) {
                        ChatLink.refresh(this)
                    } else GateLink.note("Проверьте замок, подключение бота и «Отвечать»")
                }.show()
        }
        dialog.show()
    }

    private fun firstDialog() {
        val owner = ChatPrefs.owner(this)
        val user = owner?.key?.let(GateTelegram::userId)
        val bot = GateLink.activeBotId()
        val dialog = AlertDialog.Builder(this).setTitle("Писать первым в Telegram")
            .setNegativeButton("Закрыть", null)
        when {
            owner == null || user == null -> dialog.setMessage("Сначала отметьте свой аккаунт в «Мой тг».")
            bot == null -> dialog.setMessage("Дождитесь подключения бота.")
            ChatPrefs.consent(this) == null -> dialog.setMessage("Сначала разрешите ответы кнопкой «Отвечать».")
            else -> {
                dialog.setMessage("${owner.name} ($user)\n\n" + firstInfo(bot))
                if (ChatPrefs.first(this) == null) dialog.setPositiveButton("Включить") { _, _ ->
                    enableFirst(user, bot)
                }
            }
        }
        if (ChatPrefs.hasFirst(this)) dialog.setNeutralButton("Отключить") { _, _ ->
            ChatPrefs.revokeFirst(this)
            ChatLink.refresh(this)
        }
        dialog.show()
    }

    /** «Это я»: выбрать свой аккаунт среди тех, кто писал боту в личку. */
    private fun ownerDialog() {
        lifecycleScope.launch {
            val peers = withContext(Dispatchers.IO) {
                runCatching { com.uroboros.llm.ChatDatabase.getInstance(applicationContext).chatLineDao().directPeers(5) }.getOrDefault(emptyList())
            }
            val held = ChatPrefs.owner(this@GateActivity)
            val b = AlertDialog.Builder(this@GateActivity).setTitle("Мой телеграм")
            if (peers.isEmpty()) {
                b.setMessage(
                    (held?.let { "Сейчас отмечен: ${it.name} (${it.key.id}).\n\n" } ?: "") +
                        "Напишите боту из своего телеграма в личку, потом откройте это окно снова — здесь появится ваше имя."
                )
            } else {
                b.setItems(peers.map { "${it.name} (${it.sender})" }.toTypedArray()) { _, i ->
                    val p = peers[i]
                    val key = PersonKey(p.sender)
                    val user = GateTelegram.userId(key)
                    val bot = GateLink.activeBotId()?.takeIf { ChatPrefs.consent(this@GateActivity) != null }
                    fun mark() {
                        ChatPrefs.setOwner(this@GateActivity, key, p.name)
                        ChatLink.refresh(this@GateActivity)
                    }
                    val info = "${p.name} (${p.sender}) — ваш аккаунт. Сказанное с него ляжет в вашу память без подписи."
                    val dialog = AlertDialog.Builder(this@GateActivity).setTitle("Это я?")
                        .setNegativeButton("Отмена", null)
                    if (bot != null && user != null) {
                        dialog.setMessage(info + "\n\n" + firstInfo(bot))
                            .setPositiveButton("Это я, присылать") { _, _ -> mark(); enableFirst(user, bot) }
                            .setNeutralButton("Только отметить") { _, _ -> mark() }
                    } else {
                        dialog.setMessage(info + " Для первых сообщений подключите бота и разрешите ответы.")
                            .setPositiveButton("Это я") { _, _ -> mark() }
                    }
                    dialog.show()
                }
            }
            if (held != null) b.setNeutralButton("Снять отметку") { _, _ -> ChatPrefs.clearOwner(this@GateActivity); ChatLink.refresh(this@GateActivity) }
            b.setNegativeButton("Закрыть", null).show()
        }
    }

    /** Имена агента для сортировщика в группах — все формы через запятую. */
    private fun namesDialog() {
        val field = EditText(this).apply {
            hint = "Александр, Саша, …"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(ChatPrefs.names(this@GateActivity).joinToString(", "))
        }
        AlertDialog.Builder(this)
            .setTitle("Имена агента")
            .setMessage("Все формы, какими агента зовут в группах: падежи, уменьшительные, латиницей. Через запятую.")
            .setView(field)
            .setPositiveButton("Сохранить") { _, _ -> ChatPrefs.setNames(this, field.text.toString()); ChatLink.refresh(this) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Ввод токена: поле скрыто, как пароль; токен никуда, кроме хранилища, не идёт. */
    private fun tokenDialog() {
        val field = EditText(this).apply {
            hint = "токен от @BotFather"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Токен бота агента")
            .setMessage("Токен хранится только в этом телефоне, закрытый ключом хранилища. Никому его не пересылайте.")
            .setView(field)
            .setPositiveButton("Сохранить") { _, _ -> saveToken(field.text.toString().trim()) }
            .setNeutralButton("Стереть") { _, _ -> clearToken() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun saveToken(token: String) {
        if (!GateBotApi.looksLikeToken(token)) {
            statusView.append("\nТокен не сохранён: не похож на токен (номер, двоеточие, длинный хвост).")
            return
        }
        lifecycleScope.launch {
            ChatPrefs.forgetGroups(this@GateActivity)
            ChatPrefs.revokeFirst(this@GateActivity)
            ChatLink.refresh(this@GateActivity)
            val error = withContext(Dispatchers.IO) { runCatching { GateTokenStore.write(applicationContext, token) }.exceptionOrNull() }
            statusView.append(if (error == null) "\nТокен сохранён." else "\nТокен не сохранён: ${error.javaClass.simpleName}")
            // Строки о телеграме в стене (llm.BuildSelfDescription) — по ключу бота.
            if (error == null) ProcessObjects.get(applicationContext).llmEngine.refreshBuildLines()
        }
    }

    private fun moveButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    /**
     * Переезд отсюда: адрес и код с экрана нового телефона. Поле адреса
     * начинается с начала своего адреса — в одной сети обычно отличается
     * только последнее число.
     */
    private fun moveDialog() {
        val prefix = MoveRunner.localAddresses().firstOrNull()?.let(MoveCode::prefixOf).orEmpty()
        val address = EditText(this).apply {
            hint = "адрес нового телефона"
            inputType = InputType.TYPE_CLASS_PHONE
            setSingleLine()
            setText(prefix)
            setSelection(prefix.length)
        }
        val code = EditText(this).apply {
            hint = "код с экрана нового телефона"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            addView(address)
            addView(code)
        }
        AlertDialog.Builder(this)
            .setTitle("Переезд на другой телефон")
            .setMessage(
                "На новом телефоне: врата → «Принять агента». Введите адрес и код с его экрана. " +
                    "На время передачи агент здесь замирает; когда новый примет всё, агент здесь замрёт насовсем — " +
                    "копия памяти останется, стереть её можно потом.",
            )
            .setView(box)
            .setPositiveButton("Переехать") { _, _ ->
                val a = MoveCode.parseAddress(address.text.toString())
                val c = MoveCode.parse(code.text.toString())
                when {
                    a == null -> statusView.append("\nПереезд не начат: «${address.text}» — не адрес домашней сети")
                    c == null -> statusView.append("\nПереезд не начат: код — ${MoveCode.DIGITS} цифр")
                    else -> MoveRunner.send(this, a, c)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun clearToken() {
        lifecycleScope.launch {
            ChatPrefs.forgetGroups(this@GateActivity)
            ChatPrefs.revokeFirst(this@GateActivity)
            ChatLink.refresh(this@GateActivity)
            withContext(Dispatchers.IO) { runCatching { GateTokenStore.clear(applicationContext) } }
            statusView.append("\nТокен стёрт.")
            ProcessObjects.get(applicationContext).llmEngine.refreshBuildLines()
        }
    }
}
