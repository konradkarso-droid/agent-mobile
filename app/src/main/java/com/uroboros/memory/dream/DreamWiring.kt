package com.uroboros.memory.dream

import android.content.Context
import androidx.room.withTransaction
import com.uroboros.gate.link.ChatPrefs
import com.uroboros.llm.ConversationTimes
import com.uroboros.llm.JournalStore
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.TrustedMediator

/**
 * Сборка классов памяти сна из Context (L4). Сами классы (L3) Context не знают:
 * их основной конструктор принимает готовые Dao, а тесты подставляют подделки.
 * Функции здесь носят имена классов, поэтому вызов `CuriosityGauge(context)`
 * выглядит как раньше, а класс от Android не зависит.
 *
 * Чего нет: проверки, что сборка берёт те же Dao, что и основной конструктор, —
 * набор и порядок держатся только на типах, то есть на компиляторе.
 */
fun CuriosityGauge(context: Context): CuriosityGauge =
    CuriosityGauge(MemoryDatabase.getInstance(context))

fun CuriosityAskMarker(context: Context): CuriosityAskMarker {
    val db = MemoryDatabase.getInstance(context)
    val times = ConversationTimes(context)
    return CuriosityAskMarker(db.dreamDao(), db.dreamServedDao(), suspend { times.ownerReplyAt() })
}

fun MirrorChecker(context: Context): MirrorChecker =
    MirrorChecker(MemoryDatabase.getInstance(context).mirrorDao(), MirrorMeter(context)::record)

/** Локальный счётчик. Ни текста реплик, ни их времени, ни идентификаторов. */
internal class MirrorMeter(context: Context) {
    private val prefs = context.getSharedPreferences("mirror_levels", Context.MODE_PRIVATE)
    private fun history() = prefs.getString("first_v1", null).orEmpty()
    fun report() = MirrorLevels.report(history())
    fun record(sample: String) = synchronized(lock) {
        prefs.edit().putString("first_v1", MirrorLevels.add(history(), sample)).apply()
    }
    private companion object { val lock = Any() }
}

fun UnpromptedLeaderGauge(context: Context): UnpromptedLeaderGauge {
    val db = MemoryDatabase.getInstance(context)
    return UnpromptedLeaderGauge(db.dreamDao(), db.stickerDao())
}

fun AgentRecaller(context: Context): AgentRecaller {
    val db = MemoryDatabase.getInstance(context)
    return AgentRecaller(db.stickerDao(), db.agentRecallDao())
}

/** [plotWords] спрашивается при каждом показе: словарь грузится после открытия экрана. */
fun DreamView(context: Context, plotWords: () -> DreamPlot.Words?): DreamView {
    val db = MemoryDatabase.getInstance(context)
    return DreamView(db.dreamDao(), db.stickerDao(), plotWords)
}

fun DreamRecall(context: Context): DreamRecall {
    val db = MemoryDatabase.getInstance(context)
    return DreamRecall(db.dreamDao(), db.dreamServedDao(), db.stickerDao())
}

/** Платформенная сторона [ChatIdentity]: ключ владельца и имена лежат в предпочтениях чата. */
class ChatPrefsIdentity(private val context: Context) : ChatIdentity {
    override fun ownerKeyId(): String? = ChatPrefs.owner(context)?.key?.id
    override fun names(): List<String> = ChatPrefs.names(context)
}

/** Платформенная сторона [PickupDisk]: одна строка в SharedPreferences. */
class PrefsPickupDisk(context: Context) : PickupDisk {
    private val prefs = context.getSharedPreferences("screen_dream_pickup", Context.MODE_PRIVATE)
    override fun read(): String? = prefs.getString("pending", null)
    override fun write(value: String) { prefs.edit().putString("pending", value).apply() }
    override fun clear() { prefs.edit().remove("pending").apply() }
}

/** Вход с экрана и из службы; вызывающему нужен `import com.uroboros.memory.dream.checker`. */
suspend fun SelfClaimReader.checker(context: Context): SelfClaim.Checker? {
    val db = MemoryDatabase.getInstance(context)
    return checker(ChatPrefsIdentity(context), db.stickerDao(), db.dreamDao())
}

/** Вход с экрана и из службы; вызывающему нужен `import com.uroboros.memory.dream.restore`. */
fun DreamPickup.restore(context: Context) {
    restore(PrefsPickupDisk(context))
}

fun DreamPickupMarker(context: Context): DreamPickupMarker {
    val db = MemoryDatabase.getInstance(context)
    return DreamPickupMarker(db.dreamServedDao(), db.stickerDao())
}

fun PassportReader(context: Context, mediator: TrustedMediator): PassportReader =
    PassportReader(MemoryDatabase.getInstance(context).stickerDao(), ChatPrefsIdentity(context), mediator)

fun SelfGapReader(context: Context, store: JournalStore): SelfGapReader {
    val db = MemoryDatabase.getInstance(context)
    return SelfGapReader(
        db.stickerDao(), db.conclusionDao(), db.dreamDao(), ChatPrefsIdentity(context), store,
    ) { SelfClaimReader.checker(context) }
}

/** Платформенная сторона [Transactor]: транзакция Room. */
class RoomTransactor(private val db: MemoryDatabase) : Transactor {
    override suspend fun inTransaction(block: suspend () -> Unit) {
        db.withTransaction { block() }
    }
}
