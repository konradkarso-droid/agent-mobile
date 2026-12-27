"""Общий сбой, независимая проверка и отказ при отсутствии опоры."""
from dataclasses import replace
from unittest import TestCase

from code_gap_fixtures import project
from gate_objection import challenge, code_profile, counterexample
from gate_objection_study import check
from gate_sources_study import paths, switch
from source_check import Receipt, Trace
from task_transfer import Case


FORMS = {(True, False, False), (True, True, False),
         (False, False, True), (False, True, True)}
ORIGINAL = (True, False, False) * 2


def fixture(lang):
    folder = project.HERE / "shipping" / lang
    _, _, files, _ = project.read_snapshot(folder / "project.json", language=lang)
    return files


def revision(lang, files):
    return project.describe("shipping", {k: lang for k in sorted(files)}, files)[1]


class ObjectionTest(TestCase):
    def test_equal_is_derived_from_nearest_alternative(self):
        for row in FORMS:
            self.assertEqual(counterexample(row, FORMS-{row}), 1)
        self.assertEqual(counterexample((True, False, True), [(False, False, True)]), 0)
        self.assertIsNone(counterexample(ORIGINAL[:3], [ORIGINAL[:3]]))

    def test_exact_source_only(self):
        for lang, path in [("python", "delivery.py"), ("kotlin", "Delivery.kt")]:
            files = fixture(lang)
            old = revision(lang, files)
            self.assertEqual(code_profile(lang, old, files), ORIGINAL)
            files[path] = files[path].replace(b"amount >", b"amount >=")
            self.assertIsNone(code_profile(lang, old, files))
            self.assertEqual(code_profile(lang, revision(lang, files), files), switch(ORIGINAL, 1))
            files[path] += b"\n"
            self.assertIsNone(code_profile(lang, revision(lang, files), files))

    def test_shared_runtime_error_needs_a_different_check(self):
        files = fixture("python")
        broken = switch(ORIGINAL, 1)
        case = Case(revision("python", files), broken)
        def run(rows, snapshot, mode="diverse"):
            return check(case, FORMS, "python", paths("separate"), rows, snapshot, mode, broken)
        self.assertEqual(run(broken, files, "queue"), ("PASS", (0, 1, 2)))
        self.assertEqual(run(broken, files), ("CODE_VETO", (1, 4, "source-code")))
        self.assertEqual(run(ORIGINAL, None), ("PROBE_VETO", (1,)))
        self.assertEqual(run(broken, None)[0], "DEFER")

    def test_same_transcript_in_two_worlds_cannot_decide(self):
        files = fixture("kotlin")
        for actual in [ORIGINAL, switch(ORIGINAL, 1)]:
            if actual != ORIGINAL:
                files["Delivery.kt"] = files["Delivery.kt"].replace(b"amount >", b"amount >=")
            case = Case(revision("kotlin", files), ORIGINAL)
            for source, expected in [(None, "DEFER"), (files, "PASS" if actual == ORIGINAL else "CODE_VETO")]:
                status, _ = check(case, FORMS, "kotlin", paths("separate"), ORIGINAL,
                                  source, "diverse", ORIGINAL)
                self.assertEqual(status, expected)

    def test_stale_copy_or_forged_receipt_cannot_supply_a_vote(self):
        case = Case("one", ORIGINAL)
        graph = {"execution": (), "copy": ("execution",), "probe": (), "source-code": ()}
        def forbidden(*args):
            self.fail("Лишнее чтение")
        def attempt(candidate, read):
            return challenge(case.scopes, ORIGINAL, FORMS, "kotlin", graph,
                             [case.read(s).trace for s in case.scopes],
                             lambda s: [candidate(s)], read, forbidden)
        self.assertEqual(attempt(lambda s: Trace(s, "copy", "x"), forbidden)[0], "DEFER")
        self.assertEqual(attempt(lambda s: Trace(replace(s, revision="old"), "probe", "x"),
                                 forbidden)[0], "DEFER")
        self.assertEqual(attempt(lambda s: Trace(s, "probe", "x"), forbidden)[0], "DEFER")
        self.assertEqual(attempt(lambda s: Trace(s, "probe", s.question[0]),
                                 lambda t: Receipt(replace(t, packet="x"), False))[0], "DEFER")
