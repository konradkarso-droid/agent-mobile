"""Проверки общего срока, совместного решения и разделения прогноза и факта."""
from dataclasses import replace
from fractions import Fraction
from itertools import product
from unittest import TestCase
from unittest.mock import patch

from gate_finish import Finish, Session, nominations, offers
from gate_finish_cost import Timer
from gate_finish_study import contest, direction, setup
from gate_unlock import Job, Receipt, Scope, Trace, play
from gate_unlock_study import reader, review
from test_gate_unlock import simple, shop


def brute(jobs, state, budget, ticks):
    """Медленная сверка по сырым строкам без кэша и сокращений планировщика."""
    if all(len(group) == 1 for group in state):
        return 1
    if not ticks:
        return 0
    best = 0
    for j, rows in enumerate(state):
        for i, price in enumerate(jobs[j].prices):
            if price > budget:
                continue
            answers = {jobs[j].rows[n][i] for n in rows}
            if len(answers) < 2:
                continue
            wins = 0
            for value in answers:
                group = tuple(n for n in rows if jobs[j].rows[n][i] == value)
                after = state[:j] + (group,) + state[j+1:]
                wins += brute(jobs, after, budget-price, ticks-1)
            best = max(best, wins)
    return best


class FinishTest(TestCase):
    def test_exact_matches_raw_enumeration_with_unresolvable_rows(self):
        for bits in product((False, True), repeat=6):
            rows = {(j,): bits[2*j:2*j+2] for j in range(3)}
            task = Job.build("one", "v1", {"x": ()}, ("x",),
                             (("x", (0,)), ("x", (1,))), (2, 1), rows)
            p = Finish([task, simple()])
            for budget in (1, 2, 3, 4):
                for ticks in (0, 1, 2, 3):
                    self.assertEqual(p.forecast(p.start, budget, ticks).wins,
                                     brute(p.jobs, p.start, budget, ticks))

    def test_one_more_tick_does_not_buy_resources(self):
        p = Finish([shop((2, 1)), simple()])
        self.assertEqual(p.forecast(p.start, 3, 10).chance, 0)
        self.assertEqual(p.forecast(p.start, 10, 2).chance, 0)
        self.assertEqual(p.forecast(p.start, 4, 3).chance, 1)
        for invalid in (-1, False, 2.5):
            with self.assertRaises(ValueError):
                Session(p, invalid)
            with self.assertRaises(ValueError):
                p.forecast(p.start, invalid, 4)

    def test_zero_chance_keeps_partial_work_and_stops_before_extra_read(self):
        p = Finish([simple(), simple("extra")])
        calls = []
        def read(j, i, scope):
            calls.append(j)
            return Receipt(Trace(scope, "tests", "a"), 1)
        for ticks in (0, 1):
            session = Session(p, ticks)
            run = play(session, "finish", 9, read)
            self.assertEqual((run.status, run.spent, len(calls)), ("deadline", ticks, ticks))
        self.assertEqual(session.predictions[0].chance, 0)
        self.assertEqual(len(run.steps[0].opened), 1)

    def test_cached_answer_does_not_change_executor_or_reveal_a_version(self):
        p = Finish([simple(), simple("more")])
        tables = [dict(zip(job.keys, job.rows)) for job in p.jobs]
        for x, y in product((0, 1), repeat=2):
            run = play(Session(p, 2), "finish", 2, reader([(x,), (y,)], "direct"))
            self.assertEqual(run.state, ((x,), (y,)))
            self.assertEqual(review(p.jobs, tables, run), 2)
        self.assertEqual(p.solve.cache_info().misses, 3)

    def test_false_or_missing_receipt_overrides_certain_prediction(self):
        p = Finish([simple()])
        stale = Scope("other", "old", ("extra", ()))
        self.assertEqual(p.forecast(p.start, 1, 1).chance, 1)
        for source, status in [(lambda *_: None, "missing"),
                               (lambda *_: Receipt(Trace(stale, "tests", "a"), 1), "missing"),
                               (reader([(3,)], "unexpected"), "conflict")]:
            run = play(Session(p, 1), "finish", 1, source)
            self.assertEqual((run.status, run.state), (status, ()))

    def test_limit_is_not_zero_probability(self):
        p = Finish([simple()], limit=0)
        session = Session(p, 1)
        run = play(session, "finish", 1, lambda *_: self.fail("Лишнее чтение"))
        self.assertEqual((run.status, run.spent, session.predictions), ("limit", 0, []))
        with self.assertRaises(ValueError):
            play(Session(p, 1), "teams", 1, lambda *_: None)

    def test_third_seat_cannot_evict_a_distinct_nomination(self):
        p = Finish([simple()])
        q = p.available(p.start)[0]
        a = replace(q, index=0, gain=Fraction(4))
        b = replace(q, index=1, split=Fraction(3, 4))
        c = replace(q, index=2, impact=9)
        self.assertEqual(offers([q, a, b, c], "dissent"), (a, b, c))
        self.assertEqual(offers([q], "dissent"), (q,))

    def test_more_players_than_seats_and_no_free_information(self):
        jobs, tables, budget, ticks = setup(62, 3)
        p = Finish(jobs, "dissent")
        group = p.options(2, p.start[2])
        self.assertEqual([x.index for x in nominations(group)], [2, 2, 0])
        self.assertEqual([x.index for x in offers(group, "dissent")], [2, 0, 1])
        for method, expected in [("teams", 32), ("dissent", 64), ("finish", 64)]:
            plan = Finish(jobs, method)
            self.assertEqual(plan.forecast(plan.start, budget, ticks).wins, expected)
            observed = 0
            for rows in product(*(t.values() for t in tables)):
                run = play(Session(plan, ticks), method, budget, reader(rows, "real"))
                review(jobs, tables, run)
                observed += run.status == "unique"
            self.assertEqual(observed, expected)

    def test_cycle_is_detected_in_both_directions_but_not_for_ties(self):
        order = {"open": [3, 1, 2], "distinguish": [2, 3, 1], "depend": [1, 2, 3]}
        pairs = contest(order)
        self.assertEqual(direction(pairs), 1)
        self.assertEqual(direction([(l, w, t) for w, l, t in pairs]), -1)
        self.assertEqual(direction([(1, 1, 1)] + pairs[1:]), 0)

    def test_response_time_does_not_enter_planning_measurement(self):
        ticks = [0]
        def now():
            ticks[0] += 1
            return ticks[0]
        def slow(j, i, scope):
            ticks[0] += 1000000
            return Receipt(Trace(scope, "direct", "s"), 0)
        with patch("gate_finish_cost.time.process_time_ns", now), patch(
                "gate_finish_cost.time.perf_counter_ns", now):
            timer = Timer([simple()], 1, "dissent")
            run = play(timer, "dissent", 1, slow)
        self.assertEqual((run.status, timer.cpu, timer.wall), ("unique", 3, 9))
