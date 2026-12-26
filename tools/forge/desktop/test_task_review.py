"""Границы опыта без компилятора. На действующей JVM отдельно
исполняются task_review_study.py, task_transfer.py и проверки GapStudy."""
from collections import Counter
from dataclasses import replace
from itertools import product
from pathlib import Path
import tempfile
import unittest

from source_check import Receipt, Trace
from task_lessons import Ring
from task_review import investigate, review, support, witness
from task_scale import Scale, dictionary
from task_transfer import Case, record


class ReviewTest(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.TemporaryDirectory()
        self.addCleanup(self.home.cleanup)
        self.root = Path(self.home.name)
        (self.root / ".stand").mkdir()
        self.seed = {(a, b, not a) for a, b in product((False, True), repeat=2)}
        self.small = Scale(dictionary(self.seed, self.seed), "profile")
        self.wide = Scale(dictionary(None, self.seed), "profile")
        self.case = Case("v1", (True, False, True, True, False, False))
        self.scopes = self.case.scopes
        self.ring = Ring(self.root, "python", self.seed, self.seed)
        self.initial = self.small.run(self.scopes, self.case.read)
        self.final = self.wide.run(self.scopes, self.case.read)

    def silent(self, *args):
        self.fail("Лишнее обращение")

    def court(self, *fields):
        # Сверка протокола. Подлинный Суд вызывается в парном опыте.
        if fields[0] == "court":
            _, observed, *rows = fields
            self.selected, = [(i, s[-1]) for i, s in enumerate(rows) if s[:-1] == observed]
            return "selected", str(self.selected[0])
        if fields == ("-",):
            return "stop", "NO_CONTROL"
        return "stop", "FIT" if str(fields[0]) == self.selected[1] else "VETO"

    def test_incomplete_profile_and_exhausted_budget(self):
        self.assertNotEqual(self.initial.answer, self.case.row)
        self.assertEqual(support(self.wide, self.scopes, self.initial), ())
        for opts, expected in (({"extra": 0}, "LIMIT"), ({"budget": 4}, "LIMIT"),
                               ({"priority": lambda log: False}, "DEFERRED")):
            _, result = investigate(self.silent, self.small, self.wide, self.scopes, self.case.read, **opts)
            self.assertEqual((result.status, result.answer), (expected, None))
        self.assertEqual(review(self.silent, self.wide, self.scopes, self.initial,
                                {}, self.silent, self.silent), ("UNKNOWN", 0))

    def test_already_fits_task(self):
        def equal(forms):
            return Scale(dictionary(forms, self.seed), "equal")
        _, r = investigate(self.silent, equal(self.seed), equal(None), self.scopes, self.case.read,
                           budget=1, priority=self.silent)
        self.assertIs(r.answer, False)
        self.assertEqual(len(r.receipts), 1)

    def test_question_and_missing_or_wrong_revision(self):
        for status in ("MISSING", "INVALID", "READY"):
            calls = []
            def read(q):
                calls.append(q)
                if q != self.scopes[2] or status == "READY":
                    return self.case.read(q)
                if status == "INVALID":
                    return Receipt(Trace(replace(q, revision="v0"), "execution", "stale"), True)
                return None

            def engine(command, *args):
                if command == "refine":
                    return "offer", "0,1"
                if command == 4:
                    return "read", "4"
                if command == "-":
                    return "done", "NO_ANSWER", "0,1", "1"
                return "done", "UNIQUE", "1", "1"
            _, r = investigate(engine, self.small, self.wide, self.scopes, read, budget=5)
            self.assertEqual((r.status, len(set(calls)), len(calls)), (status, 5, 5))
            self.assertEqual(r.answer, self.case.row if status == "READY" else None)

    def test_unrelated_control_required(self):
        for graph in ({"execution": (), "copy": ("execution",)}, {"execution": ()}):
            def copy(q):
                return [Trace(q, "copy", "new")]
            self.assertEqual(review(self.court, self.wide, self.scopes, self.final,
                                    graph, copy, self.silent), ("NO_CONTROL", 0))

    def save(self, control=None, repeated=None):
        return record(self.court, self.ring, self.small, self.wide, self.case, self.final,
                      control or self.case.row, repeated or self.case.row, Counter())

    def test_two_views_and_reopening(self):
        before = self.ring.snapshot()
        self.assertEqual(self.save(), "refuted")
        self.assertFalse(before.forms or before.warnings)
        boards = Ring(self.root, "python", self.seed, self.seed).snapshot()
        self.assertEqual(boards.forms, {self.case.row[:3]})
        self.assertTrue(boards.warned(self.small, self.scopes, self.initial.receipts))
        self.assertFalse(boards.warned(self.small, self.scopes, self.initial.receipts[:-1]))
        other = Scale(dictionary(self.seed, self.seed), "same")
        self.assertFalse(boards.warned(other, self.scopes, self.initial.receipts))
        self.assertEqual(Ring(self.root, "kotlin", self.seed, self.seed).snapshot(), before)
        self.assertEqual(self.save(), "unchanged")
        self.assertEqual(len(self.ring.book.access()), 1)

    def test_noise_and_lack_of_evidence_do_not_teach(self):
        wrong = (False,) + self.case.row[1:]
        self.assertEqual(self.save(control=wrong), "VETO")
        self.assertEqual(self.save(repeated=wrong), "unconfirmed")
        other = replace(self.final, answer=self.initial.answer)
        self.assertEqual(self.ring.close(self.silent, self.small, self.wide, self.scopes,
                         other, {}, self.silent, self.silent, self.silent), "unresolved")
        self.assertEqual(self.ring.book.access(), [])

    def test_repeated_control_cannot_teach(self):
        graph = {"execution": (), "check": (), "again": ("check",)}
        readings = {witness(q): self.case.read(q).value for q in self.scopes}
        result = self.ring.close(self.court, self.small, self.wide, self.scopes, self.final, graph,
                                 lambda q: [Trace(q, "check", str(q))],
                                 lambda t: Receipt(t, readings[t.scope]),
                                 lambda q: Receipt(Trace(q, "again", str(q)), self.case.read(q).value))
        self.assertEqual(result, "unconfirmed")
        self.assertEqual(self.ring.book.access(), [])
