package com.uroboros.memory.dream

import android.content.Context
import com.uroboros.llm.ConversationTimes
import com.uroboros.memory.MemoryDatabase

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
    MirrorChecker(MemoryDatabase.getInstance(context).mirrorDao())

fun UnpromptedLeaderGauge(context: Context): UnpromptedLeaderGauge {
    val db = MemoryDatabase.getInstance(context)
    return UnpromptedLeaderGauge(db.dreamDao(), db.stickerDao())
}

fun AgentRecaller(context: Context): AgentRecaller {
    val db = MemoryDatabase.getInstance(context)
    return AgentRecaller(db.stickerDao(), db.agentRecallDao())
}

fun DreamRecall(context: Context): DreamRecall {
    val db = MemoryDatabase.getInstance(context)
    return DreamRecall(db.dreamDao(), db.dreamServedDao(), db.stickerDao())
}
