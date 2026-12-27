"""Границы допуска Любопытства и цены контроля на одной очереди."""
from dataclasses import replace
from fractions import Fraction
from itertools import product
import unittest

from agreement import Offer, assess, probe, schedule
from task_scale import Scale, dictionary
from task_transfer import Case


class AgreementTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        cls.models = {
            task: (Scale(dictionary(seed - {(False, False, True)}, seed), task),
                   Scale(dictionary(seed, seed), task), Scale(dictionary(None, seed), task))
            for task in ("same", "profile", "above")
        }

    def silent(self, *args):
        self.fail("Лишний вопрос или обращение к TOTE")

    def test_same_prefix_and_opposite_results_give_same_offer(self):
        small, wide, full = self.models["same"]
        for below in (False, True):
            case = Case(str(below), (True, False, below, True, False, False))
            first = small.run(case.scopes, case.read)
            self.assertTrue(first.answer)
            self.assertEqual(full.run(case.scopes, case.read).answer, not below)
            self.assertEqual(assess(small, wide, full, case.scopes, first),
                             Offer("GAP", Fraction(1, 2), 6))

    def test_no_read_on_agreement_without_gap_or_partial_prefix(self):
        small, wide, full = self.models["above"]
        case = Case("v", (False, False, True, True, False, False))
        first = small.run(case.scopes, case.read)
        self.assertEqual(assess(small, wide, full, case.scopes, first).kind, "SETTLED")
        self.assertEqual(probe(self.silent, small, full, case.scopes, first, self.silent), first)
        partial = small.run(case.scopes, self.silent, budget=0)
        self.assertEqual(assess(small, wide, full, case.scopes, partial).kind, "INCOMPLETE")

    def test_long_requires_two_inconclusive_branches_for_every_question(self):
        small, wide, full = self.models["profile"]
        case = Case("v", (False, False, False, False, False, True))
        first = small.run(case.scopes, case.read)
        self.assertEqual(assess(small, wide, full, case.scopes, first).kind, "LONG")
        case = Case("v", (True, False, True, False, False, True))
        first = small.run(case.scopes, case.read)
        self.assertEqual(assess(small, full, full, case.scopes, first).kind, "DISPUTE")

    def test_replay_rejects_foreign_or_truncated_receipts_before_read(self):
        small, wide, full = self.models["same"]
        row = (True, False, True, True, False, False)
        case = Case("v", row)
        first = small.run(case.scopes, case.read)
        for scopes, result in ((Case("other", row).scopes, first),
                               (case.scopes, replace(first, receipts=first.receipts[:-1])),
                               (case.scopes, replace(first, answer=False))):
            with self.assertRaises(ValueError):
                probe(self.silent, small, full, scopes, result, self.silent)
        with self.assertRaises(ValueError):
            assess(small, full, wide, case.scopes, first)
        with self.assertRaises(ValueError):
            assess(small, wide, self.models["profile"][2], case.scopes, first)

    def test_deferred_and_missing_are_not_confirmations(self):
        small, _, full = self.models["same"]
        case = Case("v", (True, False, True, True, False, False))
        first = small.run(case.scopes, case.read)
        result = probe(self.silent, small, full, case.scopes, first, self.silent, selected=False)
        self.assertEqual((result.status, result.answer), ("DEFERRED", None))
        with self.assertRaises(ValueError):
            probe(self.silent, small, full, case.scopes, first, self.silent, selected=Fraction(1, 2))
        calls = []

        def read(scope):
            calls.append(case.scopes.index(scope))
            return None

        replies = {"refine": ("offer", "0,1"), 4: ("read", "4"),
                   "-": ("done", "NO_ANSWER", "0,1", "1")}
        result = probe(lambda cmd, *args: replies[cmd], small, full, case.scopes, first, read)
        self.assertEqual(calls, [2])
        self.assertEqual((result.status, result.answer), ("MISSING", None))

    def test_reserve_and_ties_are_local_to_a_batch(self):
        gap = Offer("GAP", Fraction(1, 2), 6)
        donors = [Offer("LONG")] * 6
        candidates = [Offer("DISPUTE"), gap, gap, Offer("GAP", Fraction(), 4)]
        self.assertEqual(schedule(candidates), (True, False, False, False))
        self.assertEqual(schedule(candidates + donors), (True, True, False, False) + (False,) * 6)
        self.assertEqual(schedule(candidates + donors, average=True),
                         (1, Fraction(1, 2), Fraction(1, 2), 0) + (0,) * 6)
        self.assertEqual(schedule(candidates + donors, controls=False),
                         (True, True, True, False) + (True,) * 4 + (False,) * 2)
        self.assertEqual(schedule(candidates + donors[:5]), (True, False, False, False) + (True,) * 5)

    def test_cheaper_check_wins_for_same_gain(self):
        candidates = [Offer("GAP", Fraction(1, 2), n) for n in (6, 5)]
        self.assertEqual(schedule(candidates + [Offer("LONG")] * 6),
                         (False, True, True) + (False,) * 5)
