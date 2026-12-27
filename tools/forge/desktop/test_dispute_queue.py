"""Возврат с паузы и границы доверия. Протокол TOTE здесь задан явно,
исполняемый цикл и независимый Суд проверяются в dispute_study.py."""
from dataclasses import replace
from itertools import product
from pathlib import Path
import tempfile
import unittest

from dispute_queue import Job, load, reserve, resume, save, ticket
from task_review import investigate, support
from task_scale import Scale, dictionary
from task_transfer import Case


class ReturnTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        cls.models = {task: (Scale(dictionary(seed - {(False, False, True)}, seed), task),
                            Scale(dictionary(None, seed), task)) for task in ("profile", "same")}

    def setUp(self):
        self.case = Case("v1", (False, False, False, False, False, True))
        self.job, self.first = self.example("profile")
        self.pending = {"a": ticket(self.job, self.first.receipts)}

    def example(self, task):
        small, full = self.models[task]
        scopes = self.case.scopes
        job = Job(small, full, full, scopes, self.silent, self.silent)
        return job, small.run(scopes, self.case.read)

    def silent(self, *args):
        self.fail("Лишнее обращение")

    def exchange(self, *script):
        replies = iter(script)

        def send(command, *args):
            expected, *reply = next(replies)
            self.assertEqual(expected, command)
            return reply

        return send

    def test_budget_includes_control_and_age_alone_never_expires(self):
        self.assertEqual(reserve(self.job, self.first.receipts), (2, 7))
        for limit in (0, 1, 2, 6):
            out, counts = resume(self.silent, self.pending, {"a": self.job}, limit)
            self.assertEqual(out["a"], ("DEFERRED", None))
            self.assertEqual((counts["cost"], counts["pending"]), (0, 1))
        with self.assertRaises(ValueError):
            resume(self.silent, self.pending, {}, -1)

    def test_changed_revision_task_or_dictionary_and_explicit_cancellation(self):
        scopes = Case("v2", self.case.row).scopes
        variants = [replace(self.job, scopes=scopes), self.example("same")[0],
                    replace(self.job, wide=self.job.small), None]
        for current in variants:
            queue = self.pending.copy()
            out, counts = resume(self.silent, queue, {"a": current}, 10)
            self.assertEqual(out["a"], ("STALE" if current else "CANCELLED", None))
            self.assertEqual((queue, counts["cost"]), ({}, 0))

    def test_missing_source_waits_without_reads(self):
        out, _ = resume(self.silent, self.pending, {}, 10)
        self.assertEqual(out["a"], ("UNAVAILABLE", None))
        self.assertIn("a", self.pending)

    def test_pause_between_two_questions_survives_reload(self):
        calls = []

        def read(scope):
            calls.append(self.case.scopes.index(scope))
            if len(calls) != 2:
                return self.case.read(scope)

        send = self.exchange(("refine", "offer", "0,1,2,3"), (3, "read", "3"),
                             (0, "offer", "0,1"), (4, "read", "4"),
                             ("-", "done", "NO_ANSWER", "0,1", "2"))
        job = replace(self.job, read=read)
        out, stats = resume(send, self.pending, {"a": job}, 7)
        self.assertEqual((out["a"], stats["cost"]), (("MISSING", None), 2))
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "pending.json"
            save(path, self.pending)
            queue = load(path)
        send = self.exchange(("refine", "offer", "0,1"), (4, "read", "4"),
                             (0, "done", "UNIQUE", "0", "1"))
        job = replace(job, audit=lambda result: ("FIT", len(support(job.full, job.scopes, result))))
        out, stats = resume(send, queue, {"a": job}, 6)
        self.assertEqual((calls, queue, stats["cost"]), ([1, 2, 2], {}, 6))
        self.assertEqual(out["a"], ("FIT", self.case.row))

    def test_early_answer_releases_places_in_same_pass(self):
        job, first = self.example("same")
        job = replace(job, read=self.case.read, audit=lambda result: ("FIT", 2))
        # На две худшие ветки нужно 14. Первая развилка сразу выявляет
        # различие двух функций, достаточно одного вопроса и двух сверок.
        for release, closed in ((False, 1), (True, 2)):
            jobs = dict.fromkeys(("x", "y"), job)
            queue = {k: ticket(job, first.receipts) for k in jobs}
            script = (("refine", "offer", "0,1,2,3"), (4, "read", "4"),
                      (0, "done", "ANSWER", "0,2", "1"))
            out, stats = resume(self.exchange(*(script * closed)), queue, jobs, 10, release=release)
            self.assertEqual((len(queue), stats["cost"], stats["series"]), (2 - closed, 3 * closed, closed))
            self.assertEqual(out["x"], ("FIT", False))

    def test_no_control_waits_and_veto_closes_without_confirmation(self):
        log = self.first.receipts + tuple(self.case.read(self.case.scopes[i]) for i in (1, 2))
        queue = {"a": ticket(self.job, log)}
        for verdict, checks in (("NO_CONTROL", 0), ("VETO", 1)):
            job = replace(self.job, audit=lambda result: (verdict, checks))
            out, stats = resume(self.silent, queue, {"a": job}, 5)
            self.assertEqual(out["a"], (verdict, None))
            self.assertEqual((stats["questions"], stats["cost"]), (0, checks))
            self.assertEqual("a" in queue, verdict == "NO_CONTROL")

    def test_bad_prefix_or_packet_before_any_new_call(self):
        binding, rows = self.pending["a"]
        for damaged in (rows[:-1], list(reversed(rows)), rows + rows[:1],
                        rows + [[1, "execution", rows[0][2], True]], rows + [[-1, "x", "new", True]]):
            with self.assertRaises(ValueError):
                resume(self.silent, {"a": (binding, damaged)}, {"a": self.job}, 10)
        foreign = Case("v2", self.case.row)
        for extra in (foreign.read(foreign.scopes[1]), self.first.receipts[0], None):
            with self.assertRaises(ValueError):
                investigate(self.silent, self.job.small, self.job.full, self.case.scopes,
                            self.silent, previous=self.first, continuation=(extra,))

    def test_shorter_case_can_pass_without_displacing_the_oldest(self):
        job, first = self.example("same")
        job = replace(job, audit=lambda result: ("FIT", 2))
        self.pending["b"] = ticket(job, first.receipts + (self.case.read(job.scopes[2]),))
        out, stats = resume(self.silent, self.pending, {"a": self.job, "b": job}, 2)
        self.assertEqual(list(self.pending), ["a"])
        self.assertEqual(out, {"a": ("DEFERRED", None), "b": ("FIT", False)})
        self.assertEqual((stats["questions"], stats["checks"]), (0, 2))

    def test_incomplete_control_cannot_sign_off(self):
        log = self.first.receipts + tuple(self.case.read(self.case.scopes[i]) for i in (1, 2))
        for checks in (0, 1, 6):
            job = replace(self.job, audit=lambda result: ("FIT", checks))
            queue = {"a": ticket(job, log)}
            with self.assertRaises(ValueError):
                resume(self.silent, queue, {"a": job}, 6)
            self.assertIn("a", queue)
