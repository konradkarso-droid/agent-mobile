"""Какой вопрос видит Любопытство до открытия скрытого значения."""
from fractions import Fraction
from itertools import product
import unittest

from question_study import audit
from task_review import compatible, forecast, investigate, next_question
from task_scale import Scale, dictionary
from task_transfer import Case


class QuestionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        cls.small = Scale(dictionary(seed - {(True, True, False)}, seed), "delivery_only")
        cls.wide = Scale(dictionary(seed | {(True, False, True)}, seed), "delivery_only")
        cls.full = Scale(dictionary(None, seed), "delivery_only")
        cls.left = compatible(cls.wide, ((3, True), (0, True)))

    def silent(self, *args):
        self.fail("Лишнее действие")

    def test_only_below_limit_can_reverse_the_answer_in_one_probe(self):
        self.assertEqual(len(self.left), 6)
        self.assertEqual(forecast(self.wide, self.left, False), {1: 0, 2: Fraction(1, 3), 4: 0})
        self.assertEqual(next_question(self.wide, self.left, False, 1), 2)
        self.assertEqual(next_question(self.wide, self.left, False, 2), 1)
        self.assertIsNone(next_question(self.wide, self.left, False, 0))
        self.assertIsNone(next_question(self.wide, self.left[:2], False, 1))
        self.assertEqual(forecast(self.wide, (), False), {})
        self.assertEqual(forecast(self.wide, self.left[:2], False), {})

    def test_tie_preserves_tree_including_zero_gain(self):
        for model in (self.small, self.wide, self.full):
            ties = 0
            for left, (default, _) in model.questions.items():
                scores = forecast(model, left, False)
                selected = next_question(model, left, False, 1)
                self.assertEqual(scores[selected], max(scores.values()))
                if scores[default] == max(scores.values()):
                    self.assertEqual(selected, default)
                    ties += len(scores) > 1 and not any(scores.values())
            self.assertGreater(ties, 0)

    def test_one_offer_before_the_answer(self):
        # У шести реализаций совпадают два первых наблюдения.
        # Ответы и даже адрес редакции не участвуют в выборе третьего.
        changed = 0
        for k in self.left:
            case = Case(f"rev-{k}", self.wide.table[k])
            log = []

            def read(scope):
                log.append(case.scopes.index(scope))
                return case.read(scope)

            def send(command, *args):
                if command == "refine":
                    self.assertEqual(args[:3], (2, 1, "task"))
                    return "offer", "0,1,2,3,4,5"
                if len(log) == 2:
                    self.assertEqual(command, 3)
                    return "read", "3"
                group = [str(j) for j, key in enumerate(self.left)
                         if self.wide.table[key][2] == command]
                return "done", "ANSWER" if command else "LIMIT", ",".join(group), "1"

            before, after = investigate(send, self.small, self.wide, case.scopes, read,
                                        policy="change", extra=1)
            self.assertEqual(log, [3, 0, 2])
            self.assertIs(before.answer, False)
            self.assertIs(after.answer, True if case.row[2] else None)
            changed += after.status == "READY"
        self.assertEqual(changed, 2)

    def test_no_offer_if_deferred_out_of_budget_or_resolved(self):
        case = Case("v", self.wide.table[self.left[0]])
        for options, status in (({"extra": 0}, "LIMIT"), ({"budget": 2}, "LIMIT"),
                                ({"priority": lambda _: False}, "DEFERRED")):
            before, after = investigate(self.silent, self.small, self.wide, case.scopes, case.read,
                                        policy="change", **options)
            self.assertEqual(after.status, status)
            self.assertEqual(before.receipts, after.receipts)
            self.assertIsNone(after.answer)
        before, after = investigate(self.silent, self.small, self.small, case.scopes, case.read,
                                    policy="change")
        self.assertEqual(before, after)

    def test_missing_answer_is_not_a_negative_answer(self):
        case = Case("v", self.wide.table[self.left[0]])
        offer = ",".join(map(str, range(len(self.left))))
        replies = {"refine": ("offer", offer), 3: ("read", "3"),
                   "-": ("done", "NO_ANSWER", offer, "1")}

        def read(scope):
            return None if scope == case.scopes[2] else case.read(scope)

        before, after = investigate(lambda cmd, *args: replies[cmd], self.small, self.wide,
                                    case.scopes, read, policy="change", extra=1)
        self.assertEqual(after.status, "MISSING")
        self.assertEqual(after.receipts, before.receipts)
        self.assertIsNone(after.answer)

    def test_unseen_rule_can_invalidate_agreement(self):
        case = Case("v", (True, False, True, True, False, False))
        result = self.small.run(case.scopes, case.read)
        self.assertIs(result.answer, False)
        self.assertIs(self.full.run(case.scopes, case.read).answer, True)
        self.assertEqual(audit(self.silent, self.full, case.scopes, result, case.row), ("UNKNOWN", 0))
