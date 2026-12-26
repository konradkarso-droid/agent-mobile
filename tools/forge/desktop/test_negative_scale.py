"""Проверки разделения памяти, прогноза и оценки на шести признаках."""
from collections import Counter, defaultdict
from dataclasses import replace
from fractions import Fraction
from itertools import product
import unittest

from negative_scale import Warnings, describe, leaves
from negative_scale_study import BUDGETS, Trial, allocate, score
from task_lessons import Boards, shortcut
from task_scale import Scale, TASKS, dictionary
from task_transfer import Case


class NegativeScaleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        cls.models = {n: (Scale(dictionary(cls.seed, cls.seed), n),
                          Scale(dictionary(None, cls.seed), n)) for n in TASKS}
        cls.row = (True, False, True, True, False, False)
        old = Case("v1", cls.row)
        code = cls.models["profile"][0].run(old.scopes, old.read).code
        cls.boards = Boards(frozenset(), frozenset([shortcut(code)]))
        cls.index = Warnings(cls.boards, cls.models)

    def ratings(self, task, row):
        case = Case("v2", row)
        model = self.models[task][0]
        return self.index.scores(model, case.scopes, model.run(case.scopes, case.read))

    def test_scales_and_no_double_vote(self):
        same = self.ratings("profile", self.row)
        self.assertEqual((same["exact"], same["local"], same["cascade"]), (1, 1, 4))
        bonus = self.ratings("profile", self.row[:4] + (True, False))
        self.assertEqual((bonus["exact"], bonus["local"], bonus["cascade"]), (0, 1, 3))
        other = self.ratings("profile", (False, True, False, False, True, True))
        self.assertEqual((other["local"], other["feature"], other["cascade"]), (0, 1, 2))
        transfer = self.ratings("same", self.row)
        self.assertEqual((transfer["feature"], transfer["across"], transfer["cascade"]), (0, 1, 1))
        self.assertIsNone(self.ratings("above", self.row))

    def test_unknown_answer_and_hidden_flip_have_identical_priority(self):
        self.assertEqual(self.ratings("profile", self.row),
                         self.ratings("profile", (True, False, False) + self.row[3:]))
        self.assertEqual(self.ratings("profile", self.row)["forecast"], Fraction(1, 2))
        case = Case("v3", self.row)
        base = self.models["profile"][0]
        partial = base.run(case.scopes, case.read, budget=1)
        self.assertIsNone(self.index.scores(base, case.scopes, partial))

    def test_no_fabricated_cause(self):
        # За пределами трёх форм ответ может измениться по двум причинам.
        old = Scale(dictionary(self.seed - {(False, False, True)}, self.seed), "profile")
        wide = self.models["profile"][1]
        facts = ((0, False), (3, False), (4, False))
        self.assertEqual(describe(old, wide, facts).gaps, frozenset())
        known = describe(self.models["profile"][0], wide, facts + ((1, False),))
        self.assertEqual(known.gaps, {("free_delivery", 2)})

    def test_path_roundtrip_and_domain(self):
        for narrow, wide in self.models.values():
            paths = tuple(leaves(narrow, narrow.root))
            self.assertEqual(len({c for c, _ in paths}), len(paths))
            for code, facts in paths:
                self.assertEqual(len(facts), code.size)
                self.assertEqual(len(dict(facts)), code.size)
                self.assertIsNotNone(narrow.decode(code))
        changed = {n: (w, w) for n, (_, w) in self.models.items()}
        self.assertFalse(Warnings(self.boards, changed).risks)

    def test_wrong_receipt_or_mixed_task(self):
        case = Case("v2", self.row)
        base = self.models["profile"][0]
        outcome = base.run(case.scopes, case.read)
        old = replace(outcome, receipts=outcome.receipts[:-1])
        with self.assertRaises(ValueError):
            self.index.scores(base, case.scopes, old)
        with self.assertRaises(ValueError):
            describe(base, self.models["same"][1], ())
        mixed = dict(self.models)
        mixed["profile"] = (self.models["profile"][1],) * 2
        with self.assertRaises(ValueError):
            Warnings(self.boards, mixed)

    def test_fair_budget(self):
        self.assertEqual(allocate([0, 1, 0, 2, 1], 2), (0, Fraction(1, 2), 0, 1, Fraction(1, 2)))
        self.assertEqual(allocate([0, 0], 0), (0, 0))
        with self.assertRaises(ValueError):
            allocate([1], 2)
        queue = [Trial(i, {"exact": i % 2, "uniform": 0}, False, bad, True)
                 for i in range(10) for bad in (False, True)]
        stats = defaultdict(Counter)
        score(stats, queue)
        self.assertEqual(stats["cases"]["balanced"], 10)
        for size in BUDGETS:
            for mode in ("exact", "uniform"):
                self.assertEqual(stats[mode][f"{size}_fixed"], size / 2)
                self.assertEqual(stats[mode][f"{size}_confirmed"], size / 2)
        queue[0].ranks["exact"] = 1
        with self.assertRaises(ValueError):
            score(defaultdict(Counter), queue)
