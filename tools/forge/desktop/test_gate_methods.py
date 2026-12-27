"""Конкуренция способов перед обучением. Проверка не знает истинной версии."""
from dataclasses import replace
from itertools import product
from unittest import TestCase

from gate_methods import inspect
from gate_methods_study import INPUTS, evidence
from gate_sources_study import switch
from source_check import Receipt
from test_gate_objection import FORMS, ORIGINAL, fixture, revision


PROFILES = tuple(sorted(a + b for a, b in product(FORMS, repeat=2)))


def setup(*, code=False, direct=ORIGINAL, raw=ORIGINAL, **kwargs):
    files = fixture("python")
    return evidence("shipping", revision("python", files), "python", files if code else None,
                    raw, direct, **kwargs)


def inspect_shop(args, claim=ORIGINAL, **kwargs):
    return inspect(INPUTS["shipping"], claim, PROFILES, *args, **kwargs)


class MethodsTest(TestCase):
    def test_only_ordinary_answers_cannot_confirm(self):
        for args in (setup(direct=None), setup(linked=True)):
            r = inspect_shop(args)
            self.assertEqual(r.status, "DEFER")
            self.assertGreater(r.remaining, 0)
            self.assertNotIn("change", r.steps)
        originals, graph, read = setup()
        for parents in (("probe",), ("change",), ("unknown",)):
            self.assertEqual(inspect_shop((originals, dict(graph, change=parents), read)).status, "DEFER")

    def test_missing_budget_is_not_a_free_control(self):
        for budget in range(8):
            for actual, claim in ((ORIGINAL, ORIGINAL), (ORIGINAL, switch(ORIGINAL, 1))):
                result = inspect_shop(setup(direct=actual, raw=claim), claim, budget=budget)
                self.assertLessEqual(result.spent, budget)
                self.assertLessEqual(len(result.steps), 3)
                if claim == actual:
                    self.assertEqual(result.status, "PASS" if budget >= 5 else "DEFER")
                else:
                    self.assertNotEqual(result.status, "PASS")

    def test_choice_changes_with_sources_and_cost(self):
        self.assertEqual(inspect_shop(setup(), budget=5).steps, ("change", "change", "control"))
        self.assertEqual(inspect_shop(setup(code=True), budget=3).steps, ("source-code",))
        self.assertEqual(inspect_shop(setup(), policy="one").status, "DEFER")
        self.assertEqual(inspect_shop(setup(), policy="free").steps, ("change", "change"))

    def test_no_read_after_veto(self):
        claim = switch(ORIGINAL, 1)
        originals, graph, read = setup(raw=claim)
        calls = []

        def once(q):
            self.assertFalse(calls)
            calls.append(q)
            return read(q)

        result = inspect_shop((originals, graph, once), claim)
        self.assertEqual((result.status, result.spent), ("VETO", 2))

    def test_corrupted_channel_defers_even_if_everyone_agrees(self):
        claim = switch(ORIGINAL, 1)
        args = setup(raw=claim, transmit=lambda row: switch(row, 1))
        self.assertEqual(inspect_shop(args, claim, policy="free").status, "PASS")
        outcome = inspect_shop(args, claim)
        self.assertEqual((outcome.status, outcome.steps[-1]), ("DEFER", "control"))
        self.assertEqual(inspect_shop(setup(code=True, raw=claim, direct=claim), claim).status, "VETO")

    def test_wrong_packet_revision_type_or_missing_control(self):
        originals, graph, read = setup()
        for bad in (lambda q: Receipt(replace(q, packet="other"), read(q).value),
                    lambda q: Receipt(replace(q, scope=replace(q.scope, revision="old")), read(q).value),
                    lambda q: Receipt(q, bool(read(q).value)),
                    lambda q: None if q.scope.question[0] == "control" else read(q)):
            self.assertEqual(inspect_shop((originals, graph, bad)).status, "DEFER")
        alien = replace(originals[0], scope=replace(originals[0].scope, revision="old"))
        self.assertEqual(inspect_shop(((alien, *originals[1:]), graph, self.fail)).status, "DEFER")

    def test_unavailable_method_spends_slot_and_replans(self):
        originals, graph, read = setup(code=True)
        result = inspect_shop((originals, graph, lambda q: None if q.scope.question[0] == "change" else read(q)))
        self.assertEqual(result.status, "PASS")
        self.assertIn("source-code", result.steps)
        self.assertEqual(result.steps.count("change"), 1)
        self.assertLessEqual(result.spent, 7)

    def test_dictionary_order_and_unfamiliar_claim(self):
        args = setup()
        first = inspect_shop(args)
        self.assertEqual(inspect(INPUTS["shipping"], ORIGINAL, PROFILES[::-1], *args), first)
        for claim in ((1, *ORIGINAL[1:]), (False,)*6, ORIGINAL[:-1]):
            self.assertEqual(inspect_shop((*args[:2], self.fail), claim).status, "DEFER")

    def test_selective_fault_and_the_limit_of_the_control(self):
        def selective(row):
            return switch(row, 1) if row[0] != row[2] else row
        claim = switch(ORIGINAL, 1)
        args = setup(raw=claim, transmit=selective)
        self.assertEqual(inspect_shop(args, claim, policy="zeros").status, "PASS")
        self.assertEqual(inspect_shop(args, claim).status, "DEFER")
        # Если программа уже выдала искажённый профиль до передачи,
        # сам канал исправен и пропускает даже контрольный пример.
        self.assertEqual(inspect_shop(setup(raw=claim, direct=claim), claim).status, "PASS")

    def test_all_pairs_with_one_failing_transport(self):
        counts = {"PASS": 0, "VETO": 0}
        for actual, claim in product(PROFILES, repeat=2):
            r = inspect_shop(setup(raw=claim, direct=actual), claim, budget=5)
            self.assertEqual(r.status, "PASS" if claim == actual else "VETO")
            counts[r.status] += 1
        self.assertEqual(counts, {"PASS": 16, "VETO": 240})

    def test_constant_offset_cannot_be_proved_by_differences(self):
        inputs = INPUTS["ledger"]
        claim = (1, 2, 3)
        profiles = (claim, (2, 3, 4))
        args = evidence("ledger", "revision", "python", None, claim, profiles[1])
        self.assertEqual(inspect(inputs, claim, profiles, *args).status, "DEFER")

    def test_copy_and_unknown_scope_do_not_get_to_vote(self):
        originals, graph, read = setup()
        copy = replace(originals[0], direct=False)
        self.assertEqual(inspect_shop(((copy, *originals[1:]), graph, self.fail)).status, "DEFER")
        self.assertEqual(inspect_shop((originals, {}, self.fail)).status, "DEFER")
        with self.assertRaises(ValueError):
            inspect_shop(setup(), budget=True)

    def test_auto_revisits_the_first_pair_before_any_read(self):
        # Одинаковая длина всех строк. Первый локально выгодный выбор
        # оставляет альтернативы, которые нельзя снять одной парой.
        rows = tuple(tuple(int(bit) for bit in row) for row in
                     ("0000", "1011", "0010", "0100", "0011", "1110", "0101", "1000", "0111"))
        inputs = tuple(("f", (i,)) for i in range(4))
        originals, graph, _ = setup()
        calls = []

        def read(trace):
            calls.append(trace)
            method, positions = trace.scope.question
            return Receipt(trace, positions if method == "control" else 0)

        def run(mode):
            calls.clear()
            result = inspect(inputs, rows[0], rows, originals, graph, read, budget=5, policy=mode)
            self.assertEqual(len(result.steps), len(calls))
            return result
        self.assertEqual(run("quick").status, "DEFER")
        self.assertEqual(run("auto").status, "PASS")
        self.assertEqual(len(calls), 3)
        self.assertEqual(run("guarded").status, "PASS")

    def test_auto_preserves_a_second_check_when_both_routes_exist(self):
        for budget in range(3, 8):
            claim = switch(ORIGINAL, 1)
            args = setup(code=True, raw=claim, direct=claim)
            r = inspect_shop(args, claim, budget=budget, policy="auto")
            self.assertEqual(r.status, "VETO")
            self.assertIn("source-code", r.steps)
            self.assertLessEqual(r.spent, budget)
