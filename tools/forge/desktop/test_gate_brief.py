"""Открытые требования не могут быть получены из проверяемой программы."""
from itertools import product
import unittest

from gate_brief import Order, TRIPLES
from gate_brief_study import CASES, PAIRS, expected, words
from task_scale_study import questions


DELIVERY = "Бесплатная доставка от 100 ₽"
BONUS = "Бонус свыше 100 ₽"
EXAMPLE = ("bonus", (100, 100), False)


class BriefTest(unittest.TestCase):
    def test_explicit_decisions_in_both_languages(self):
        for pair, english in product(PAIRS, (False, True)):
            order = Order(100, words(pair, english=english))
            self.assertEqual(order.state, "DRAFT")
            self.assertIsNone(order.question)
            self.assertEqual(order.compare(expected(pair)), ("MATCH", ()))
            for lang in ("python", "kotlin"):
                self.assertIn("free_delivery(", order.draft(lang))
                self.assertIn("bonus(", order.draft(lang))

    def test_one_missing_boundary_preserves_other_part(self):
        for reply, sign in ((True, "<="), (False, "<")):
            job = Order(100, DELIVERY + ", бонус до 100 рублей")
            saved = job.fragment(0, "kotlin")
            self.assertIsNotNone(saved)
            self.assertIsNone(job.fragment(1, "python"))
            self.assertIsNone(job.draft("kotlin"))
            q = job.question
            self.assertEqual((q.role, q.amount), (1, 100))
            self.assertIn("100", q.text())
            self.assertTrue(job.reply(q, reply))
            self.assertEqual(saved, job.fragment(0, "kotlin"))
            self.assertEqual(job.parts[1].sign, sign)
            self.assertIsNotNone(job.draft("python"))

    def test_recover_from_an_existing_example(self):
        job = Order(100, "Free delivery from 100 RUB and bonus up to 100 RUB.", [EXAMPLE])
        self.assertIsNone(job.question)
        self.assertEqual(job.parts[1].sign, "<")

    def test_only_the_conflicting_part_is_frozen(self):
        for clause in ("Бонус от 100 ₽", "Бонус не более 100 рублей"):
            job = Order(100, DELIVERY + ". " + clause, [EXAMPLE])
            self.assertEqual(job.state, "CONFLICT")
            self.assertEqual(len(job.parts[1].conflict), 2)
            self.assertIsNone(job.question)
            self.assertIsNone(job.draft("python"))
            self.assertIsNone(job.fragment(1, "kotlin"))
            self.assertEqual(job.parts[0].sign, ">=")
            self.assertEqual(job.compare(expected((0, 0)))[0], "CONFLICT")

    def test_side_conflict_and_unknown_rule_are_different(self):
        a = ("free_delivery", (105, 100), True)
        b = ("free_delivery", (101, 100), False)
        c = ("free_delivery", (99, 100), True)
        self.assertEqual(Order(100, examples=[a, b]).state, "CONFLICT")
        self.assertEqual(Order(100, examples=[a, c]).state, "OUTSIDE")

    def test_no_assumption_on_unrecognised_fragments(self):
        for text in ("Бонус до 100 ₽, кроме выходных", "Бонус не от 100 ₽", "Бонус от 100.50 ₽",
                     "Бонус от 200 ₽", "Бонус от 100 долларов", "Бонус от 100 ₽ для всех, кроме меня",
                     "No bonus from 100 RUB", ".", "x" * 1025, None):
            with self.assertRaises(ValueError, msg=str(text)):
                Order(100, text)
        for example in (("bonus", (100, 100), 0), ("bonus", (100, 99), True),
                        ("unknown", (100, 100), True), ("bonus", (True, 100), True)):
            with self.assertRaises(ValueError):
                Order(100, examples=[example])

    def test_question_scope_expiry_and_cancellation(self):
        a, b = Order(100), Order(100)
        q = a.question
        for question, value in ((b.question, True), (q, 1), (q, None), (q, "нет")):
            self.assertFalse(a.reply(question, value))
        self.assertTrue(a.reply(q, True))
        self.assertFalse(a.reply(q, False))
        other = a.question
        a.cancel()
        self.assertFalse(a.reply(other, False))
        self.assertIsNone(a.question)
        self.assertIsNone(a.fragment(0, "python"))
        self.assertEqual(a.compare(expected((1, 2)))[0], "CANCELLED")

    def test_self_agreement_does_not_decide_the_order(self):
        row = expected((1, 1))
        job = Order(100, DELIVERY + ". " + BONUS)
        self.assertEqual(job.compare(row), ("VETO", (DELIVERY.lower(),)))
        self.assertEqual(job.compare(row[:-1])[0], "INCOMPLETE")
        self.assertEqual(job.compare(row[:-1] + (0,))[0], "INCOMPLETE")
        missing = Order(100, BONUS)
        q = missing.question
        self.assertEqual(missing.compare(row)[0], "ASK")
        self.assertIs(missing.question, q)
        self.assertEqual(job.state, "DRAFT")

    def test_every_mask_keeps_known_answers_and_terminates(self):
        for pair, mask in product(PAIRS, range(64)):
            values = dict(zip(questions(100), expected(pair), strict=True))
            data = [(fn, args, values[fn, args]) for i, (fn, args) in enumerate(values) if mask & (1 << i)]
            seen = {(fn, args) for fn, args, _ in data}
            order = Order(100, examples=data)
            for _ in range(4):
                if not order.question:
                    break
                q = order.question
                key = questions(100)[q.role * 3 + 101 - q.amount]
                self.assertNotIn(key, seen)
                seen.add(key)
                self.assertTrue(order.reply(q, values[key]))
            self.assertEqual(order.state, "DRAFT")
            self.assertEqual(order.compare(expected(pair)), ("MATCH", ()))

    def test_unknown_family_does_not_pass_for_a_comparison(self):
        self.assertNotIn((True, True, True), TRIPLES)
        job = Order(100, BONUS, [("free_delivery", (100, 100), True),
                                 ("free_delivery", (101, 100), True)])
        self.assertEqual(job.compare((True, True, True) + CASES[1][2])[0], "OUTSIDE")


if __name__ == "__main__":
    unittest.main()
