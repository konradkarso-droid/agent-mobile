"""Возврат с уже оплаченными показаниями. Настоящие TOTE и Суд работают
в reuse_study.py. Здесь проверяем границы допуска и молчание источника."""
from dataclasses import replace
from itertools import product
from pathlib import Path
import tempfile
import unittest

from dispute_queue import Job, load, resume, save, ticket
from open_readings import OpenReadings
from source_check import Trace
from task_review import review
from task_scale import Scale, dictionary
from task_transfer import Case


class OpenReadingsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        cls.small = Scale(dictionary(seed - {(False, False, True)}, seed), "profile")
        cls.full = Scale(dictionary(None, seed), "profile")

    def setUp(self):
        self.case = Case("v1", (False, False, False, False, False, True))
        self.scopes = self.case.scopes
        self.job = Job(self.small, self.full, self.full, self.scopes, self.silent, self.silent)
        self.log = self.small.run(self.scopes, self.case.read).receipts
        self.queue = {"p": ticket(self.job, self.log)}
        self.equal, self.below = (self.case.read(s) for s in self.scopes[1:3])
        self.both = OpenReadings([(self.scopes, (self.below, self.equal))])

    def silent(self, *args):
        self.fail("Лишний вопрос, вызов TOTE или контроля")

    def test_receipts_keep_identity_and_order_of_the_task(self):
        log = self.both.extend(self.full, self.scopes, self.log)
        self.assertEqual(log, self.log + (self.equal, self.below))
        self.assertIs(log[-2], self.equal)
        self.assertIs(log[-1], self.below)
        self.assertEqual(self.both.extend(self.full, self.scopes, log), log)
        with self.assertRaises(TypeError):
            self.both.receipts[self.scopes[1]] = self.below

    def test_first_unknown_question_returns_control_to_cycle(self):
        later = OpenReadings([(self.scopes, (self.below,))])
        self.assertEqual(later.extend(self.full, self.scopes, self.log), self.log)
        one = OpenReadings([(self.scopes, (self.equal,))])
        replies = {"refine": ("offer", "0,1"), 4: ("read", "4"),
                   0: ("done", "UNIQUE", "0", "1")}
        calls = []

        def read(scope):
            calls.append(scope)
            return self.case.read(scope)

        job = replace(self.job, read=read, audit=lambda result: ("FIT", 5))
        out, stats = resume(lambda cmd, *args: replies[cmd], self.queue, {"p": job}, 6, reuse=one)
        self.assertEqual(out["p"], ("FIT", self.case.row))
        self.assertEqual(calls, [self.scopes[2]])
        self.assertEqual((stats["reused"], stats["questions"], stats["checks"]), (1, 1, 5))

    def test_control_reserve_is_mandatory_even_with_full_answer(self):
        for reuse, budget in ((None, 6), (self.both, 4)):
            out, stats = resume(self.silent, self.queue, {"p": self.job}, budget, reuse=reuse)
            self.assertEqual(out["p"], ("DEFERRED", None))
            self.assertEqual((stats["reused"], stats["cost"]), (0, 0))
            self.assertEqual(self.queue["p"], ticket(self.job, self.log))
        job = replace(self.job, audit=lambda result: ("FIT", 5))
        out, stats = resume(self.silent, self.queue, {"p": job}, 5, reuse=self.both)
        self.assertEqual(out["p"], ("FIT", self.case.row))
        self.assertEqual((stats["reused"], stats["cost"], stats["questions"]), (2, 5, 0))

    def test_copy_cannot_be_control_and_open_path_survives_pause(self):
        def court(*args):
            if args == ("-",):
                return "stop", "NO_CONTROL"
            command, observed, *variants = args
            self.assertEqual(command, "court")
            return "selected", str([v[:-1] for v in variants].index(observed))

        def audit(result):
            graph = {"execution": (), "copy": ("execution",)}
            return review(court, self.full, self.scopes, result, graph,
                          lambda scope: [Trace(scope, "copy", "other")], self.silent)

        job = replace(self.job, audit=audit)
        out, stats = resume(self.silent, self.queue, {"p": job}, 5, reuse=self.both)
        self.assertEqual((out["p"], stats["checks"]), (("NO_CONTROL", None), 0))
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "pending.json"
            save(path, self.queue)
            queue = load(path)
        self.assertEqual(queue["p"][1], ticket(job, self.log + (self.equal, self.below))[1])
        veto = replace(self.job, audit=lambda result: ("VETO", 1))
        out, stats = resume(self.silent, queue, {"p": veto}, 5)
        self.assertEqual((out["p"], stats["reused"], queue), (("VETO", None), 0, {}))

    def test_conflict_with_saved_fact_blocks_before_any_call(self):
        original = self.log[0]
        bad = replace(original, value=not original.value)
        snapshot = OpenReadings([(self.scopes, (bad,))])
        with self.assertRaises(ValueError):
            resume(self.silent, self.queue, {"p": self.job}, 7, reuse=snapshot)
        self.assertEqual(self.queue["p"], ticket(self.job, self.log))

    def test_wrong_revision_and_withdrawal_precede_reuse(self):
        other = Case("other", self.case.row)
        foreign = OpenReadings([(other.scopes, (other.read(other.scopes[1]),))])
        self.assertEqual(foreign.extend(self.full, self.scopes, self.log), self.log)
        for job, reason in ((None, "CANCELLED"), (replace(self.job, scopes=other.scopes), "STALE")):
            out, stats = resume(self.silent, self.queue.copy(), {"p": job}, 7, reuse=self.both)
            self.assertEqual((out["p"], stats["reused"]), ((reason, None), 0))
