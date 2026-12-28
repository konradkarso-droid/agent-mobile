package com.uroboros.forgecheck

import com.uroboros.memory.desk.Promises
import com.uroboros.memory.nav.OwnSpeech
import com.uroboros.memory.nav.TestVerbs
import com.uroboros.will.forge.ForgeCore
import com.uroboros.will.forge.ForgeCore.Decision
import com.uroboros.will.forge.ForgeCore.MatchedProbe
import com.uroboros.will.forge.ForgeCore.MatchedProbe.Effect

/** Закрытая приёмка. Эти проверки не участвуют в выборе дерева или правил. */
fun main() {
    val profile = ForgeCore.Profile.DESKTOP
    val widths = listOf(2)
    val single = ForgeCore.select(widths, profile) { it.isEmpty() || it.last() == 1 }
    check(single.decision == Decision.UNIQUE && single.picks == listOf(1))
    check(ForgeCore.select(widths, profile) { true }.decision == Decision.AMBIGUOUS)
    check(ForgeCore.select(widths, profile) { false }.decision == Decision.EXHAUSTED)
    for (budget in 0..2) {
        val partial = ForgeCore.select(widths, profile, budget) { true }
        check(partial.decision == Decision.BUDGET && partial.picks.isEmpty())
    }

    fun trial(x: String, failed: Boolean?) = MatchedProbe.Trial(1, x, mapOf("cost" to x), failed)
    fun effect(a: Boolean?, b: Boolean?) = MatchedProbe.compare(trial("A", a), trial("B", b), "cost")
    check(effect(true, true) == Effect.BOTH_FAIL)
    check(effect(false, true) == Effect.APPEARED)
    check(effect(true, false) == Effect.CLEARED)
    check(effect(false, false) == Effect.BOTH_PASS)
    check(effect(true, null) == Effect.UNOBSERVED)
    check(MatchedProbe.compare(trial("A", true), trial("A", false), "cost") == Effect.INCOMPARABLE)

    val today = 40L * 86_400_000
    val limit = today - 14L * 86_400_000
    fun turn(text: String, at: Long?, claim: Boolean = false) =
        OwnSpeech.Turn(text, "Что с письмом?", emptyList(), at, claimed = claim)
    val turns = listOf(turn("Я напомню о письме.", limit), turn("Я напомню о сне.", limit - 1),
        turn("Я расскажу о памяти.", today), turn("Я напомню о сне.", null),
        turn("Я напомню о встрече.", today, true), turn("Я не запомню.", today))
    for (i in turns.indices) {
        val found = Promises.find(turns.drop(i) + turns.take(i), today, TestVerbs.lemmas) as Promises.Found.Ok
        check(found.promises.map { it.sentence } == listOf("Я расскажу о памяти.", "Я напомню о письме."))
        check(found.undated == 1 && found.claimSkipped == 1)
    }
    println("F33 selection 6/6, effect 6/6, mixed timelines 6/6")
}
