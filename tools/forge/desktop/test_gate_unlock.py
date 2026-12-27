"""Свойства прогноза проверяются без сборки, устройства и модели."""
from dataclasses import replace
from fractions import Fraction
from itertools import permutations
import unittest

from gate_unlock import Job, Planner, Receipt, Scope, Trace, play, requirements
from gate_unlock_study import reader, review


def shop(prices=(1, 1)):
    return Job.build("shop", "v1", {"rule": (), "use": ("rule",), "page": ("use",)},
                     ("rule",), (("page", (0,)), ("page", (1,))), prices,
                     {(i,): (i < 2, i % 2 == 0) for i in range(4)})


def simple(name="other"):
    return Job.build(name, "v1", {"extra": ()}, ("extra",), (("extra", ()),), (1,),
                     {("+",): (0,), ("-",): (1,)})


class UnlockTest(unittest.TestCase):
    def test_shared_path_and_missing_prerequisite(self):
        graph = {"a": (), "b": (), "x": ("a",), "y": ("a",), "top": ("x", "y", "b")}
        task = Job.build("test", "v1", graph, ("a", "b"), (("a", ()), ("b", ())), (1, 1),
                         {(x, y): (x, y) for x in range(2) for y in range(2)})
        self.assertEqual(task.opened((0, 1)), {"a", "x", "y"})
        plan = Planner([task])
        result = play(plan, "one", 2, reader([(0, 1)], "test"))
        self.assertEqual(result.steps[1].opened, {"top", "b"})
        self.assertEqual(review([task], [dict(zip(task.keys, task.rows))], result), 5)

    def test_pair_opens_more_than_greedy(self):
        plan = Planner([simple(), shop()])
        actual = reader([(0,), (False, True)], "test")
        short = play(plan, "one", 2, actual)
        self.assertEqual(sum(len(x.opened) for x in short.steps), 1)
        for policy in ("two", "budget"):
            run = play(plan, policy, 2, actual)
            self.assertEqual([len(x.opened) for x in run.steps], [0, 3])
            self.assertEqual(run.status, "budget")
            self.assertEqual(run.spent, 2)
        self.assertEqual(plan.best(plan.start, 2), 3)
        self.assertEqual(plan.best(plan.start, 1), 1)

    def test_independent_review_detects_early_credit(self):
        task = shop()
        run = play(Planner([task]), "two", 2, reader([(False, True)], "test"))
        first, second = run.steps
        # Итоговая сумма верна, но все три участка засчитаны слишком рано.
        bad = replace(run, steps=(replace(first, opened=second.opened),
                                  replace(second, opened=first.opened)))
        with self.assertRaises(ValueError):
            review([task], [dict(zip(task.keys, task.rows))], bad)

    def test_cost_is_paid_before_second_step(self):
        plan = Planner([simple(), shop((1, 3))])
        for budget, count in ((0, 0), (2, 1), (3, 1), (4, 3), (5, 4)):
            self.assertEqual(plan.best(plan.start, budget), count)
            run = play(plan, "budget", budget, reader([(1,), (True, False)], "test"))
            self.assertLessEqual(run.spent, budget)
            self.assertEqual(sum(len(step.opened) for step in run.steps), count)

    def test_conditional_second_question(self):
        rows = {(0,): (False, 0, 0), (1,): (False, 1, 0),
                (2,): (True, 0, 0), (3,): (True, 0, 1)}
        task = Job.build("branch", "v1", {"x": ()}, ("x",),
                         tuple(("x", (n,)) for n in range(3)), (1, 1, 1), rows)
        plan = Planner([task])
        self.assertEqual(plan.best(plan.start, 2), 1)
        for row in rows.values():
            run = play(plan, "budget", 2, reader([row], "direct"))
            self.assertEqual([x.check.index for x in run.steps], [0, 2 if row[0] else 1])
            self.assertEqual(run.status, "unique")

    def test_gain_is_weighted_by_versions(self):
        task = Job.build("x", "v1", {"f": ()}, ("f",), (("f", ()),), (1,),
                         {("a",): (True,), ("b",): (1,), ("c",): (1,)})
        plan = Planner([task])
        self.assertEqual(plan.best(plan.start, 1), Fraction(1, 3))
        self.assertEqual(play(plan, "budget", 1, reader([(1,)], "test")).status, "ambiguous")
        self.assertEqual(play(plan, "budget", 1, reader([(True,)], "test")).state, ((0,),))

    def test_no_read_for_unaffordable_or_ambiguous(self):
        plan = Planner([shop((2, 3))])
        self.assertEqual(play(plan, "budget", 1, self.fail).status, "budget")
        task = Job.build("y", "v", {"f": ()}, ("f",), (("f", ()),), (1,),
                         {("a",): (1,), ("b",): (1,)})
        self.assertEqual(play(Planner([task]), "one", 4, self.fail).status, "ambiguous")

    def test_facts_are_separate_from_planning_and_old_runs(self):
        plan = Planner([shop()])
        calls = []
        def read(j, i, scope):
            calls.append(scope)
            return Receipt(Trace(scope, "owner", str(i)), True)
        self.assertEqual(plan.best(plan.start, 9), 3)
        self.assertFalse(calls)
        first = play(plan, "budget", 2, read)
        self.assertEqual(len(set(calls)), 2)
        second = play(plan, "budget", 1, reader([(False, False)], "test"))
        self.assertEqual(second.steps[0].opened, set())
        self.assertNotEqual(first.state, second.state)
        self.assertEqual(plan.start, ((0, 1, 2, 3),))

    def test_conflict_absence_copy_and_wrong_revision(self):
        plan = Planner([simple()])
        stale = Scope("other", "old", ("extra", ()))
        for read in (lambda j, i, s: None, reader([(None,)], "test"),
                     lambda j, i, s: Receipt(Trace(stale, "test", "a"), 1),
                     lambda j, i, s: Receipt(Trace(s, "copy", "b", False), 1)):
            run = play(plan, "two", 4, read)
            self.assertEqual((run.status, run.state, run.spent), ("missing", (), 1))
        run = play(plan, "one", 4, reader([(3,)], "owner"))
        self.assertEqual((run.status, run.state), ("conflict", ()))

    def test_ties_respect_waiting_then_order(self):
        plan = Planner([simple("one"), simple("two")])
        for order in permutations([(0, 0), (1, 0)]):
            rank = {address: n for n, address in enumerate(order)}
            self.assertEqual(plan.choose(plan.start, "one", 1, [0, 3], rank)[1].job, 1)
            self.assertEqual(plan.choose(plan.start, "one", 1, [0, 0], rank)[1].job, order[0][0])

    def test_invalid_or_too_large(self):
        for graph in ({"x": ("other",)}, {"x": ("x",)}, {"y": ()}):
            with self.assertRaises(ValueError):
                requirements(graph, ("x",))
        for cost in (False, 0, -1):
            with self.assertRaises(ValueError):
                shop((cost, 2))
        with self.assertRaises(ValueError):
            play(Planner([simple()]), "one", True, self.fail)
        with self.assertRaises(ValueError):
            play(Planner([simple()]), "one", 1, self.fail, [(0, 0)] * 2)
        big = Planner([simple(str(i)) for i in range(16)])
        self.assertEqual(play(big, "budget", 1, self.fail).status, "limit")


if __name__ == "__main__":
    unittest.main()
