"""Независимый перебор с разными длительностями без подсказки ответа."""
from itertools import product
from unittest import TestCase
from unittest.mock import patch

from gate_finish import Finish
from gate_unlock import Job, play
from gate_unlock_study import reader
from gate_width import MODES, Width, Window
from gate_width_cost import Clock
from gate_width_study import sample
from test_gate_unlock import simple


def exact(jobs, state, times, budget, ticks):
    if all(len(g) == 1 for g in state):
        return 1
    wins = 0
    for j, group in enumerate(state):
        for i, cost in enumerate(jobs[j].prices):
            if budget < cost or ticks < times[j][i]:
                continue
            buckets = {}
            for v in group:
                value = jobs[j].rows[v][i]
                buckets.setdefault((type(value), value), []).append(v)
            if len(buckets) == 1:
                continue
            score = 0
            for ids in buckets.values():
                after = state[:j]+(tuple(ids),)+state[j+1:]
                score += exact(jobs, after, times, budget-cost, ticks-times[j][i])
            wins = max(wins, score)
    return wins


class WidthTest(TestCase):
    def test_ceiling_never_excludes_a_completion(self):
        for bits in product((False, True), repeat=6):
            row = {(i,): bits[2*i:2*i+2] for i in range(3)}
            task = Job.build("a", "v", {"x": ()}, ("x",),
                             (("x", (0,)), ("x", (1,))), (1, 2), row)
            times = ((2, 1), (1,))
            p = Width([task, simple()], "adaptive", times)
            for budget, ticks in product(range(5), repeat=2):
                count = exact(p.jobs, p.start, times, budget, ticks)
                self.assertGreaterEqual(p.bound(p.start, budget, ticks), count)
                self.assertEqual(p.forecast(p.start, budget, ticks).wins, count)

    def test_wide_and_narrow_first_steps_keep_the_optimum(self):
        for seed in (62, 76, 152, 175):
            jobs, _, b, t, times = sample(seed)
            ref, p = Finish(jobs), Width(jobs, "adaptive", times)
            before, after = ref.forecast(ref.start, b, t), p.forecast(p.start, b, t)
            self.assertEqual((before.wins, before.check), (after.wins, after.check))
            if seed == 76:
                self.assertEqual((after.explored, after.available), (1, 13))
            if seed == 152:
                self.assertEqual((after.explored, after.available), (13, 13))

    def test_duration_changes_first_question_before_any_read(self):
        task = Job.build("a", "v", {"x": ()}, ("x",), (("x", (0,)), ("x", (1,))),
                         (1, 2), {(0,): (0, 0), (1,): (1, 1)})
        for mode in MODES:
            p = Width([task], mode, ((4, 1),))
            self.assertEqual(p.forecast(p.start, 2, 1).check.index, 1)
            self.assertEqual(p.forecast(p.start, 2, 4).check.index, 0)
            for b, t, status in [(1, 3, "deadline"), (0, 3, "budget"), (2, 0, "deadline")]:
                r = play(Window(p, t), mode, b, lambda *_: self.fail("Лишний вопрос"))
                self.assertEqual((r.status, r.spent), (status, 0))

    def test_unreachable_goal_can_still_make_partial_progress(self):
        p = Width([simple(), simple("next")], "adaptive", ((1,), (2,)))
        s = Window(p, 2)
        r = play(s, "adaptive", 2, reader([(0,), (1,)], "test"))
        self.assertEqual((r.status, r.spent, s.left), ("deadline", 1, 1))
        self.assertEqual((s.decisions[0].wins, s.decisions[0].explored), (0, 0))

    def test_no_reported_chance_on_limit(self):
        p = Width([simple()], "adaptive", limit=0)
        s = Window(p, 1)
        r = play(s, "adaptive", 1, lambda *_: self.fail("Выход за лимит"))
        self.assertEqual((r.status, s.decisions), ("limit", []))
        for times in [(), ((True,),), ((0,),), ((1, 2),)]:
            with self.assertRaises(ValueError):
                Width([simple()], "adaptive", times)

    def test_clock_excludes_read_and_control(self):
        counter = [0]
        def now():
            counter[0] += 1
            return counter[0]
        def slow(*args):
            counter[0] += 1000000
            return reader([(0,)], "test")(*args)
        with patch("gate_finish_cost.time.perf_counter_ns", now), patch(
                "gate_finish_cost.time.process_time_ns", now):
            c = Clock([simple()], 1, "adaptive", None)
            run = play(c, "adaptive", 1, slow)
        self.assertEqual((run.status, c.cpu, c.wall), ("unique", 3, 9))
