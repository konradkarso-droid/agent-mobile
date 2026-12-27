"""Прогноз до выделения ресурса. Источники измерений и Суд не вызываются."""
from dataclasses import replace
from fractions import Fraction
from itertools import permutations, product
import unittest

from dispute_queue import Job, resume, ticket
from return_value import initial_index, prioritize
from return_value_study import expected
from task_scale import Scale, dictionary
from task_transfer import Case


class ReturnValueTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        cls.small = Scale(dictionary(seed - {(False, False, True)}, seed), "profile")
        cls.full = Scale(dictionary(None, seed), "profile")

    def silent(self, *args):
        self.fail("Прогноз запросил новое показание или контроль")

    def setUp(self):
        self.cases, self.jobs, self.queue = {}, {}, {}
        # Во всех случаях исходная задача прочитала только позиции 0, 3, 4.
        for key, equal, below in (("a", True, False), ("b", False, False), ("c", True, True)):
            case = Case(key, (False, equal, below, False, False, True))
            self.cases[key] = case
            job = Job(self.small, self.full, self.full, case.scopes, self.silent, self.silent)
            first = self.small.run(job.scopes, case.read)
            self.jobs[key] = job
            self.queue[key] = ticket(job, first.receipts)

    def index(self):
        return initial_index((c.scopes, (c.read(c.scopes[1]),)) for c in self.cases.values())

    def test_only_order_changes_and_ties_are_stable(self):
        local, scores = prioritize(self.queue, self.jobs, self.queue, {})
        self.assertEqual(list(local), ["a", "b", "c"])
        self.assertEqual(set(scores.values()), {Fraction(3, 4)})
        ranked, shared = prioritize(self.queue, self.jobs, self.queue, self.index())
        self.assertEqual(list(ranked), ["b", "a", "c"])
        self.assertEqual(shared, {"a": Fraction(1, 2), "b": 1, "c": Fraction(1, 2)})
        self.assertEqual(ranked, self.queue)
        self.assertEqual(list(self.queue), ["a", "b", "c"])
        # Даже уверенный прогноз не меняет резерв и не разрешает пропустить Суд.
        outcomes, counts = resume(self.silent, ranked, self.jobs, 6)
        self.assertEqual(outcomes["b"], ("DEFERRED", None))
        self.assertEqual((counts["cost"], counts["pending"]), (0, 3))

    def test_other_project_revision_and_input_do_not_supply_a_fact(self):
        c = self.cases["b"]
        for scopes in (tuple(replace(s, project="other") for s in c.scopes),
                       Case("other", c.row).scopes,
                       tuple(replace(s, question=(s.question[0], tuple(n + 1 for n in s.question[1])))
                             for s in c.scopes)):
            foreign = replace(c.read(c.scopes[1]).trace, scope=scopes[1])
            known = initial_index([(scopes, (replace(c.read(c.scopes[1]), trace=foreign),))])
            _, scores = prioritize(self.queue, self.jobs, self.queue, known)
            self.assertEqual(set(scores.values()), {Fraction(3, 4)})

    def test_repeated_fact_has_one_vote_and_conflicting_replay_fails(self):
        c = self.cases["a"]
        r = c.read(c.scopes[1])
        prefix = (c.scopes, (r,))
        self.assertEqual(initial_index([prefix] * 5), {c.scopes[1]: True})
        with self.assertRaises(ValueError):
            initial_index([prefix, (c.scopes, (replace(r, value=False),))])

    def test_reject_control_indirect_or_wrong_packet(self):
        c = self.cases["b"]
        r = c.read(c.scopes[1])
        for trace in (replace(r.trace, source="rerun"), replace(r.trace, direct=False),
                      replace(r.trace, packet="open-3")):
            with self.assertRaises(ValueError):
                initial_index([(c.scopes, (replace(r, trace=trace),))])

    def test_skip_missing_cancelled_and_stale(self):
        jobs = {"b": None, "c": self.jobs["a"]}
        ranked, scores = prioritize(self.queue, jobs, self.queue, self.index())
        self.assertEqual((list(ranked), scores), (list(self.queue), {}))
        outcomes, _ = resume(self.silent, ranked, jobs, 10)
        self.assertEqual([s for s, _ in outcomes.values()], ["UNAVAILABLE", "CANCELLED", "STALE"])

    def test_outsider_or_different_reserve_keeps_place(self):
        for donors in ({"a", "c"}, {"b"}, set()):
            ranked, _ = prioritize(self.queue, self.jobs, donors, self.index())
            self.assertEqual(list(ranked), list(self.queue))
        c = self.cases["b"]
        log = self.small.run(c.scopes, c.read).receipts + (c.read(c.scopes[1]),)
        self.queue["b"] = ticket(self.jobs["b"], log)
        ranked, _ = prioritize(self.queue, self.jobs, self.queue, self.index())
        self.assertEqual(list(ranked), list(self.queue))

    def test_average_matches_all_ties(self):
        scores = {"a": 1, "b": 1, "c": 2, "d": 1}
        fixed = {"b", "c"}
        for draw in range(5):
            for seats in range(draw + 1):
                orders = [sorted(order[:draw], key=scores.get, reverse=True)
                          for order in permutations(scores)]
                total = sum(len(fixed.intersection(order[:seats])) for order in orders)
                self.assertEqual(expected(scores, fixed, seats, draw=draw), Fraction(total, len(orders)))

    def test_invalid_budget_or_selection_size(self):
        for seats, draw in ((-1, 0), (3, 2), (1, 4)):
            with self.assertRaises(ValueError):
                expected({"a": 1, "b": 2}, {"b"}, seats, draw=draw)
