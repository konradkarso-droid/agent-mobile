"""Суд может запросить один следующий фрагмент без права продолжить выдачу."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import tempfile
from unittest import TestCase

from gate_bridge import Bridge
from gate_bridge_review import advance, review, stations
from gate_brief import Order
from gate_brief_study import expected, words
from gate_extra import forecast, probe


class ExtraTest(TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.text = words((0, 1))
        self.wrong = words((1, 1))
        self.code = Order(100, self.text).draft("python")
        self.branch = Bridge.create(Path(work.name)/"test", stations("python"), self.text)

    def send(self, body):
        prev = self.branch.history().received[-1]
        packet = self.branch.prepare(prev, body)
        self.assertEqual(self.branch.accept(packet), "STORED")
        return self.branch.history()

    def forbid(self, *_):
        self.fail("Вызван запрещённый поставщик")

    def trial(self, text):
        return probe(self.branch, self.branch.history(), 100, "python", lambda *_: text)

    def test_correct_draft_has_no_right_to_resume_or_learn(self):
        old = self.send(self.wrong)
        result = self.trial(self.code)
        self.assertEqual(result.status, "CANDIDATE")
        self.assertEqual(result.guard(expected((0, 1))), "DEFER")
        self.assertEqual(self.branch.history(), old)
        self.assertEqual(advance(self.branch, 100, "python", self.forbid).status, "VETO")
        self.assertEqual(self.trial(self.code).status, "SPENT")

    def test_fixing_one_problem_breaking_another(self):
        self.send(self.wrong)
        self.assertEqual(self.trial(Order(100, words((0, 0))).draft("python")).status, "SHIFTED")

    def test_right_measurement_over_wrong_code(self):
        self.send(self.text)
        old = self.send(Order(100, self.wrong).draft("python"))
        result = self.trial(json.dumps(expected((0, 1))))
        self.assertEqual(result.status, "MASKED")
        self.assertEqual(self.branch.history(), old)
        self.assertEqual(review(old, 100, "python").first, "draft-python")

    def test_reply_does_not_replace_a_measurement(self):
        self.send(self.text)
        self.send(self.code)
        old = self.send(json.dumps(expected((1, 1))))
        result = self.trial(json.dumps(expected((0, 1))))
        self.assertEqual(result.status, "MASKED")
        self.assertIsNone(self.branch.history().pending)
        self.assertFalse(self.branch.history().complete)
        self.assertEqual(self.branch.history(), old)

    def test_concurrent_retries_get_one_slot(self):
        old = self.send(self.wrong)
        with ThreadPoolExecutor(4) as pool:
            outcomes = list(pool.map(lambda _: self.trial(self.code), range(4)))
        self.assertCountEqual([v.status for v in outcomes], ["CANDIDATE"]+["SPENT"]*3)
        self.assertEqual(sum(v.called for v in outcomes), 1)
        self.assertEqual(self.branch.history(), old)

    def test_restart_after_reserve_and_rewind_cannot_reopen_slot(self):
        old = self.send(self.wrong)
        self.assertEqual(self.branch.reserve_trial(old), "RESERVED")
        self.branch = Bridge(self.branch.path, self.branch.order)
        self.assertEqual(probe(self.branch, old, 100, "python", self.forbid).status, "SPENT")
        self.branch.resume(old, old.source)
        again = self.send(self.wrong)
        self.assertEqual(probe(self.branch, again, 100, "python", self.forbid).status, "SPENT")

    def test_revise_during_trial_discards_late_evidence(self):
        old = self.send(self.wrong)

        def change(*_):
            self.branch.revise(old.source, self.text)
            return self.code

        self.assertEqual(probe(self.branch, old, 100, "python", change).status, "STALE")
        self.assertEqual(probe(self.branch, old, 100, "python", self.forbid).status, "STALE")
        self.send(self.wrong)
        self.assertEqual(self.trial(self.code).status, "CANDIDATE")

    def test_timeout_does_not_buy_another_attempt(self):
        old = self.send(self.wrong)

        def offline(*_):
            raise TimeoutError

        self.assertEqual(probe(self.branch, old, 100, "python", offline).status, "UNVERIFIED")
        self.assertEqual(probe(self.branch, old, 100, "python", self.forbid).status, "SPENT")

    def test_missing_spectrum_or_different_threshold_cannot_be_a_fix(self):
        old = self.send(self.wrong)
        result = probe(self.branch, old, 100, "python", lambda *_: self.code, lookup=lambda *_: None)
        self.assertEqual(result.status, "UNVERIFIED")
        self.branch.revise(old.source, self.text)
        self.send(self.wrong)
        self.assertEqual(self.trial(self.code.replace("100", "200")).status, "UNVERIFIED")

    def test_unsettled_or_valid_task_is_not_a_trial(self):
        for text in (self.text, "Бонус до 100", "Реши иначе"):
            self.branch.revise(self.branch.history().source, text)
            old = self.send(self.text)
            self.assertEqual(probe(self.branch, old, 100, "python", self.forbid).status, "BLOCKED")

    def test_no_trial_with_pending_or_after_first_error(self):
        old = self.send(self.wrong)
        packet = self.branch.prepare(old.received[-1], self.code)
        for _ in range(2):
            check = probe(self.branch, self.branch.history(), 100, "python", self.forbid)
            self.assertEqual(check.status, "BLOCKED")
            self.branch.accept(packet)
        self.send(json.dumps(expected((0, 1))))
        full = self.send(json.dumps(expected((0, 1))))
        self.assertEqual(probe(self.branch, full, 100, "python", self.forbid).status, "BLOCKED")

    def test_forecast_cost_ties_and_unknown_outcomes(self):
        past = (("plan", True), ("plan", False), ("observation", True))
        self.assertEqual(forecast("plan", past, 2)[0], False)
        take, estimate = forecast("plan", past, 3)
        self.assertTrue(take)
        self.assertEqual((estimate.wins, estimate.cases), (1, 2))
        self.assertEqual(forecast("plan", (), 8), (False, None))
        self.assertEqual(forecast("plan", (("plan", 1),), 8), (False, None))
        self.assertEqual(forecast("observation", past, 8), (False, None))
        self.assertFalse(forecast("plan", past+(("plan", False),), 3)[0])
        with self.assertRaises(ValueError):
            forecast("plan", past, True)
