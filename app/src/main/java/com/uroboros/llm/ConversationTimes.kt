package com.uroboros.llm

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Кто и когда говорил последним — на диске, чтобы пережить кому: когда ушла в
 * движок последняя реплика владельца и когда агент в последний раз написал
 * первым (и о чём, для прибора).
 *
 * ЗАЧЕМ НА ДИСКЕ. Из этих двух времён считаются «молчит ли владелец» и «ждёт ли
 * ответа прошлое сообщение агента» (см. initiative.InitiativeDecision и
 * dream.CuriosityAsk). В памяти процесса после комы их нет, и тогда вопрос,
 * если он хоть раз был, считался бы ждущим ответа до первой реплики владельца:
 * агент замолкал бы после каждой комы именно тогда, когда владелец молчит.
 *
 * ПОЧЕМУ В НАСТРОЙКАХ ПРИЛОЖЕНИЯ, а не в базе:
 *  - не в базе ленты: лента закрывается в архив по решению владельца, а
 *    закрытый разговор не значит, что владелец заговорил. Молчание — свойство
 *    владельца, а не разговора;
 *  - не в базе памяти: ради двух чисел там понадобились бы новая таблица и
 *    миграция, а записи памяти эти числа не описывают;
 *  - в настройках уже лежит выбранная модель, которую тело агента читает само
 *    (ModelPrefs), — то есть это место, которое служба и экран читают
 *    одинаково.
 *
 * ПИШЕТСЯ СРАЗУ (commit, а не apply): кома через секунду после реплики не
 * должна её стереть. Запись, которая не удалась, запоминается в процессе, и
 * чтение после неё отказывает: иначе на диске осталось бы старое время, и
 * агент решил бы, что владелец молчит, пока тот разговаривает.
 *
 * ЧЕГО НЕ УМЕЕТ: реплики, сказанные до появления этого файла, ему неизвестны —
 * до первой реплики владельца после установки молчание считать не с чего.
 */
class ConversationTimes(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /**
     * Пауза начинается с местного приёма. Дата отправителя (например, Telegram)
     * не может состарить только что пришедший ответ. Показания разных загрузок
     * не вычитаем. Для старой отметки используем только ту часть паузы, которая
     * помещается в текущую загрузку. После перезагрузки вопрос может опоздать.
     */
    data class Moment(val at: Long, val elapsed: Long, val boot: Int, val eventAt: Long? = at) {
        private fun comparable(other: Moment) =
            boot >= 0 && boot == other.boot && elapsed >= 0 && other.elapsed >= 0

        fun after(other: Moment): Boolean = when {
            comparable(other) -> elapsed > other.elapsed
            boot >= 0 && other.boot >= 0 && boot != other.boot -> boot > other.boot
            else -> at > other.at
        }

        fun silenceUntil(now: Moment): Long = when {
            comparable(now) -> (now.elapsed - elapsed).coerceAtLeast(0)
            at <= 0 || at > now.at || now.elapsed < 0 -> 0
            else -> minOf(now.at - at, now.elapsed)
        }
    }

    data class Initiative(val moment: Moment, val what: String) {
        val at get() = moment.at
    }

    data class Snapshot(val owner: Moment?, val initiative: Initiative?) {
        val ownerReplyAt get() = owner?.at
        val waiting get() = initiative != null && owner?.after(initiative.moment) != true

        /** Только уже проверенный ответ на личную копию текущего хода. */
        fun withReply(reply: Moment?): Snapshot =
            if (reply != null && (owner == null || reply.after(owner))) copy(owner = reply) else this
    }

    /** Прочитать времена целиком, в том числе после перезапуска процесса. */
    suspend fun read(): Snapshot = withContext(Dispatchers.IO) {
        writeFailures.entries.firstOrNull()?.let { (key, why) ->
            throw IllegalStateException("последняя запись ($key) не удалась: $why")
        }
        val values = prefs.all
        Snapshot(
            moment(values, KEY_OWNER_REPLY_AT),
            moment(values, KEY_INITIATIVE_AT)?.let { Initiative(it, values[KEY_INITIATIVE_WHAT] as? String ?: "о чём — не записано") },
        )
    }

    suspend fun ownerReplyAt(): Long? = read().ownerReplyAt

    suspend fun noteOwnerReply(at: Long) {
        val stamp = now(app, at)
        write(KEY_OWNER_REPLY_AT) { putMoment(this, KEY_OWNER_REPLY_AT, stamp) }
    }

    suspend fun noteInitiative(stamp: Moment, what: String) =
        write(KEY_INITIATIVE_AT) { putMoment(this, KEY_INITIATIVE_AT, stamp).putString(KEY_INITIATIVE_WHAT, what) }

    /** Отказ записи помнится, пока та же величина не запишется удачно. */
    private suspend fun write(key: String, edit: SharedPreferences.Editor.() -> Unit) {
        val failure = withContext(Dispatchers.IO) {
            val ok = runCatching { prefs.edit().apply(edit).commit() }
            when {
                ok.isFailure -> ok.exceptionOrNull()?.javaClass?.simpleName ?: "сбой"
                ok.getOrNull() != true -> "диск не принял запись"
                else -> null
            }
        }
        if (failure == null) {
            writeFailures.remove(key)
        } else {
            writeFailures[key] = failure
        }
    }

    companion object {
        internal fun now(app: Context, at: Long = System.currentTimeMillis()) =
            Moment(at, SystemClock.elapsedRealtime(), runCatching {
                Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1))

        internal fun putMoment(editor: SharedPreferences.Editor, key: String, stamp: Moment) =
            editor.putLong(key, stamp.at).putLong("$key/elapsed", stamp.elapsed)
                .putInt("$key/boot", stamp.boot).putLong("$key/event", stamp.eventAt ?: 0L)

        internal fun removeMoment(editor: SharedPreferences.Editor, key: String) =
            editor.remove(key).remove("$key/elapsed").remove("$key/boot").remove("$key/event")

        internal fun moment(values: Map<String, *>, key: String): Moment? {
            val at = values[key] ?: return null
            return Moment(at as Long, values["$key/elapsed"] as? Long ?: -1L, values["$key/boot"] as? Int ?: -1,
                (values["$key/event"] as? Long)?.takeIf { it > 0 })
        }

        private const val NAME = "uroboros_conversation_times"
        private const val KEY_OWNER_REPLY_AT = "owner_reply_at"
        private const val KEY_INITIATIVE_AT = "initiative_at"
        private const val KEY_INITIATIVE_WHAT = "initiative_what"

        /**
         * Неудавшиеся записи этого процесса: величина → почему. Общие на
         * процесс, а не на объект: экран и служба заводят каждый свой объект,
         * а отказ записи экрана обязана увидеть и служба.
         */
        private val writeFailures = ConcurrentHashMap<String, String>()
    }
}
