package com.uroboros.util

import org.junit.Assert.*
import org.junit.Test

class FragmentContractsTest {
    private val hash = "a".repeat(64)
    private fun function(name: String, output: String?, vararg input: String, marks: Set<FragmentContracts.Mark> = setOf(FragmentContracts.Mark.TOP_LEVEL),
                         receiver: String? = null) =
        FragmentContracts.Contract("src/Test.kt", hash, 0, 100, "", name, receiver, output, marks,
            input.mapIndexed { n, type -> FragmentContracts.Parameter("p$n", type) }, listOf("helper"))
    private fun rows(vararg c: FragmentContracts.Contract) =
        sequenceOf(FragmentContracts.header("1.9.22")) + c.asSequence().flatMap { FragmentContracts.encode(it).asSequence() } +
            sequenceOf(FragmentContracts.footer(c.size))

    @Test fun exactSignatureIsCandidateOnlyAndUnknownOutputIsNotUnit() {
        val known = function("actual", "Int", "String")
        val unknown = function("unknown", null)
        val result = FragmentContracts.search(rows(known, unknown), FragmentContracts.Query(inputs = listOf("String"), output = "Int"), 1)
        assertEquals(2, result.scanned)
        assertEquals(1, result.matches)
        assertEquals(listOf(known), result.candidates)
        assertEquals(0, FragmentContracts.search(rows(unknown), FragmentContracts.Query(output = "Unit"), 2).matches)
    }

    @Test fun roundTripEscapesNamesAndCoordinates() {
        val c = function("different\tname\\line\n", "List<String>", "String").copy(
            owner = "parent\r\n", receiver = "String", parameters = listOf(FragmentContracts.Parameter("text", "String", default = true)))
        assertEquals(listOf(c), FragmentContracts.search(rows(c), FragmentContracts.Query(), 1).candidates)
    }

    @Test fun refusesTruncatedEvenAfterFirstMatch() {
        val valid = rows(function("one", "Int")).toList()
        assertTrue(runCatching { FragmentContracts.search(valid.dropLast(1).asSequence(), FragmentContracts.Query(), 1) }.isFailure)
        assertTrue(runCatching { FragmentContracts.Index.read((valid.dropLast(1) + "END\t2").asSequence()) }.isFailure)
        assertTrue(runCatching { FragmentContracts.Index.read((valid + "surprise").asSequence()) }.isFailure)
    }

    @Test fun backwardPlanningInspectsOnlyRelevantOutputs() {
        val clutter = Array(500) { function("irrelevant$it", "Other$it") }
        val decode = function("decode", "Intermediate", "Input")
        val format = function("format", "Result", "Intermediate")
        val index = FragmentContracts.Index.read(rows(*clutter, decode, format))
        val plan = index.plan("Result", setOf("Input"), 2, 2)
        assertEquals(FragmentContracts.PlanStatus.CANDIDATE, plan.status)
        assertEquals(listOf(decode, format), plan.steps)
        assertEquals(2, plan.inspected)
        assertEquals(502, index.size)
    }

    @Test fun noUnknownPrivateGenericMemberOrSuspendAsOrdinaryPlan() {
        val top = FragmentContracts.Mark.TOP_LEVEL
        val index = FragmentContracts.Index.read(rows(
            function("inferred", null), function("hidden", "Result", marks = setOf(top, FragmentContracts.Mark.PRIVATE)),
            function("generic", "Result", marks = setOf(top, FragmentContracts.Mark.GENERIC)),
            function("member", "Result", marks = emptySet()),
            function("declarationOnly", "Result", marks = setOf(top, FragmentContracts.Mark.NO_BODY)),
            function("waiting", "Result", marks = setOf(top, FragmentContracts.Mark.SUSPEND)),
            function("receiver", "Result", receiver = "Absent")))
        assertEquals(FragmentContracts.PlanStatus.NO_CANDIDATE, index.plan("Result", emptySet(), 3, 10).status)
        assertEquals(FragmentContracts.PlanStatus.CANDIDATE, index.plan("Result", emptySet(), 3, 10, true).status)
    }

    @Test fun cycleAndBudgetAreDifferentAndNoPartialPlanPasses() {
        val index = FragmentContracts.Index.read(rows(function("a", "A", "B"), function("b", "B", "A")))
        assertEquals(FragmentContracts.PlanStatus.NO_CANDIDATE, index.plan("A", emptySet(), 4, 20).status)
        val limited = index.plan("A", emptySet(), 4, 1)
        assertEquals(FragmentContracts.PlanStatus.LIMIT, limited.status)
        assertTrue(limited.steps.isEmpty())
        assertEquals(FragmentContracts.PlanStatus.PRESENT, index.plan("A", setOf("A"), 0, 0).status)
        assertTrue(runCatching { index.plan("A", emptySet(), FragmentContracts.MAX_PLAN_DEPTH + 1, 1) }.isFailure)
    }
}
