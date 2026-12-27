"""Проверки выбора глубины и отделения затрат от прав на чтение."""
from itertools import product
from unittest.mock import patch
import unittest

from gate_depth import Adaptive
from gate_depth_study import Observer
from gate_depth_transfer import compare
from gate_unlock import Job, Planner, Receipt, Scope, Trace, play
from gate_unlock_study import reader
from test_gate_unlock import shop, simple


class DepthTest(unittest.TestCase):
    def test_budget_is_shared_across_mutually_exclusive_branches(self):
        # На каждом пути можно прочесть два ответа. Ветки не оплачивают друг друга.
        task = shop((1, 3))
        p = Adaptive([task])
        self.assertEqual(p.allocate(p.start, 3).gain, 0)
        self.assertEqual(p.allocate(p.start, 4).gain, 3)
        self.assertEqual(p.allocate(p.start, 2).gain, 0)
        first = p.choose(p.start, "auto", 4, (0,), {(0, 0): 0, (0, 1): 1})
        self.assertEqual(first[0], "ask")
        self.assertEqual(p.depth, 2)
        for row in task.rows:
            run = play(p, "auto", 4, reader([row], "direct"))
            self.assertEqual((run.status, run.spent), ("unique", 4))

    def test_complete_local_curve_matches_brute_force(self):
        for prices in ((1, 1), (2, 1)):
            for bits in product((False, True), repeat=6):
                rows = {(i,): bits[2*i:2*i+2] for i in range(3)}
                task = Job.build("one", "v1", {"x": ()}, ("x",),
                                 (("x", (0,)), ("x", (1,))), prices, rows)
                exact, local = Planner([task]), Adaptive([task])
                for limit in (3, 0, 1, 2):
                    self.assertEqual(local.allocate(local.start, limit).gain,
                                     exact.best(exact.start, limit))

    def test_no_permission_to_read_while_forecasting(self):
        p = Adaptive([shop(), simple()])
        default = {(0, 0): 0, (0, 1): 1, (1, 0): 2}
        status, check = p.choose(p.start, "auto", 2, (0, 0), default)
        self.assertEqual((status, check.job, p.depth), ("ask", 0, 2))
        self.assertEqual(p.best.cache_info().misses, 0)
        self.assertEqual(play(p, "auto", 0, self.fail).status, "budget")
        run = play(p, "auto", 2, lambda j, i, s: None)
        self.assertEqual((run.status, run.spent, run.state), ("missing", 1, ()))

    def test_wrong_version_and_unknown_outcome_do_not_count(self):
        plan = Adaptive([simple()])
        stale = Scope("other", "v0", ("extra", ()))
        run = play(plan, "auto", 1, lambda j, i, s: Receipt(Trace(stale, "tests", "a"), 1))
        self.assertEqual(run.status, "missing")
        self.assertEqual(play(plan, "auto", 1, reader([(3,)], "test")).status, "conflict")

    def test_fallback_is_visible_and_no_extra_read(self):
        jobs = [simple(), shop()]
        plan = Adaptive(jobs, limit=1)
        order = {(0, 0): 0, (1, 0): 1, (1, 1): 2}
        args = (2, (0, 0), order)
        default = plan.choose(plan.start, "one", *args)
        self.assertEqual(plan.choose(plan.start, "auto", *args), default)
        self.assertEqual(plan.reason, "limit")
        self.assertFalse(plan.memo)
        self.assertLessEqual(plan.expanded, 1)
        with self.assertRaises(ValueError):
            Adaptive(jobs, limit=True)

    def test_single_remaining_move_uses_absolute_gain(self):
        big = Job.build("large", "v1", {"x": (), "y": ("x",)}, ("x",),
                        (("y", ()),), (3,), {(0,): (True,), (1,): (False,)})
        p = Adaptive([simple(), big])
        _, check = p.choose(p.start, "auto", 3, (0, 0), {(0, 0): 0, (1, 0): 1})
        self.assertEqual((check.job, p.reason, p.expanded), (1, "last", 0))

    def test_redirect_improves_the_joint_result_but_is_not_an_oracle(self):
        first = compare(2)["results"]
        self.assertLess(first["local"]["opened"], first["auto"]["opened"])
        self.assertEqual(first["auto"]["opened"], first["budget"]["opened"])
        another = compare(28)["results"]
        self.assertGreater(another["auto"]["losses"], 0)

    def test_read_cost_is_excluded(self):
        ticks = [0]
        def clock():
            ticks[0] += 1
            return ticks[0]
        def slow(j, i, scope):
            ticks[0] += 1000000
            return Receipt(Trace(scope, "owner", "one"), 0)
        with patch("gate_depth_study.time.perf_counter_ns", clock), patch(
                "gate_depth_study.time.process_time_ns", clock):
            obs = Observer([simple()], "auto")
            result = play(obs, "auto", 1, slow)
        self.assertEqual(result.status, "unique")
        self.assertEqual(result.spent, 1)
        self.assertEqual(obs.depths, [1])
        self.assertEqual((obs.cpu, obs.wall), (3, 9))


if __name__ == "__main__":
    unittest.main()
