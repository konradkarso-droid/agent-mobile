import unittest

from gate_brief import Order
from gate_brief_study import words
from gate_distance import READ, distance, shadow


class RepairDistanceTest(unittest.TestCase):
    def setUp(self):
        self.target = Order(100, words((0, 0)))
        self.plan = Order(100, words((1, 1)))

    def run_route(self, steps, budget=3, repair=None, lookup=None):
        def read(_, code):
            import re
            return re.findall(r"amount (>=|<=|>|<) limit", code)

        repair = repair or (lambda i: self.target.fragment(i, "python"))
        return shadow(self.target, self.plan, "python", steps, budget, lookup or read, repair,
                      forecast=True)

    def test_distance_counts_all_broken_roles(self):
        self.assertEqual(distance({0, 1}, [READ, 1, 0]), 3)
        self.assertIsNone(distance({0, 1}, [READ, 0, 0]))
        self.assertEqual(distance(set(), []), 0)

    def test_third_edit_required(self):
        route = (READ, 1, 0)
        code, count, _ = self.run_route(route)
        self.assertEqual((code, count), (self.target.draft("python"), 3))
        self.assertNotEqual(self.run_route(route, 2)[0], code)

    def test_failed_edit_cannot_be_repaired_later(self):
        seen = []

        def sticky(i):
            seen.append(i)
            return self.plan.fragment(i, "python")

        text, count, _ = self.run_route((0, 1, READ), repair=sticky)
        self.assertEqual((text, count, seen), (self.plan.draft("python"), 1, [0]))

    def test_no_reading_no_claim(self):
        self.assertEqual(self.run_route((1, 0), lookup=lambda *_: None)[:2], (None, 1))
        self.assertEqual(self.run_route((1, 0), repair=lambda _: "invalid")[:2], (None, 1))

    def test_limits(self):
        for route, horizon in (((1, 0, 1, 0), 3), ((3,), 2), ((True,), 3), ((1,), 4)):
            with self.assertRaises(ValueError):
                self.run_route(route, horizon)
        self.assertEqual(self.run_route(())[0], None)
