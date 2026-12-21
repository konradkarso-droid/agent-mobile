package com.uroboros.initiative

import android.content.Context
import com.uroboros.llm.ConversationTurns
import com.uroboros.memory.MemoryDatabase
import com.uroboros.memory.dream.CuriosityAskMarker
import com.uroboros.memory.dream.CuriosityGauge
import com.uroboros.safety.HomeEventStore
import com.uroboros.safety.MemoryWatch

/**
 * Сборка источников инициативы из Context (L4); почему так и чего это не
 * проверяет — у DreamWiring (memory/dream). Источники (L3) Context не знают.
 */
fun HomeSource(context: Context): HomeSource = HomeSource(HomeEventStore(context)) { MemoryWatch.screenShown }

fun TellSource(context: Context): TellSource =
    TellSource(CuriosityGauge(context), CuriosityAskMarker(context))

fun CuriositySource(context: Context): CuriositySource =
    CuriositySource(CuriosityGauge(context), CuriosityAskMarker(context))

fun NightSource(context: Context, turns: ConversationTurns): NightSource {
    val db = MemoryDatabase.getInstance(context.applicationContext)
    return NightSource(
        db.dreamDao(), db.conclusionDao(), CuriosityGauge(context), CuriosityAskMarker(context), turns,
    )
}
