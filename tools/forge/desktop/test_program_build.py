"""L01. Проверяем отбор и выдачу. Реальный расчёт находится в accept_mixed."""

from itertools import product
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import program_build as build
import project
import run_order


class ProgramTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.out = self.root / "out"
        self.path = self.root / "order.json"
        self.job = json.loads((project.HERE / "orders/program.json").read_bytes())
        self.archive = self.out / "result.zip"

    def submit(self, answer=None):
        self.path.write_text(json.dumps(self.job))
        return run_order.run(self.root, self.path, self.out, json.dumps(answer) if answer else None)

    def test_reverse_matches_forward_even_at_zero(self):
        for size, count in ((3, 26), (4, 266)):
            trees = build.rules(size)
            self.assertEqual(len(trees), count)
            for args in product((-2, 0, 1), repeat=size):
                for tree in trees:
                    result = build.value(tree, args)
                    self.assertTrue(build.fits(tree, args, result))
                    self.assertFalse(build.fits(tree, args, result+1))

    def test_all_rules_can_be_identified_without_control(self):
        for size in (3, 4):
            for tree in build.rules(size):
                examples = [([0]*size, 0)]
                for _ in range(run_order.MAX_QUESTIONS):
                    result = build.infer(size, examples)
                    if isinstance(result, tuple):
                        break
                    q = result["question"]
                    self.assertLess(q["worst"], q["variants"])
                    args = q["inputs"]
                    examples.append((args, build.value(tree, args)))
                self.assertEqual(build.infer(size, examples), tree)

    def test_distinguishing_question_after_restart(self):
        self.job["examples"] = self.job["examples"][:1]
        with patch("mixed.checked_boundary", return_value=None) as boundary:
            first = self.submit()
            self.assertEqual(first["reason"], "needs_example")
            self.assertEqual(self.submit(), first)
            args = first["question"]["inputs"]
            answer = args[0]*args[1]+args[2]-args[3]
            self.assertEqual(self.submit([[False, *args[1:]], answer])["reason"], "wrong_question")
            self.assertEqual(self.submit([args, True])["status"], "rejected")
            boundary.assert_not_called()
            self.assertEqual(self.submit([args, answer])["status"], "blocked")
            self.job["project"] = "changed"
            self.assertEqual(self.submit([args, answer])["status"], "stale")
        self.assertFalse(self.archive.exists())

    def test_two_questions_and_rejected_change_to_the_first_input(self):
        self.job["examples"] = [[[1,1,1,1],1]]
        first = self.submit()["question"]
        a,b,c,d = first["inputs"]
        reply = [first["inputs"], (b-a)*c+d]
        second = self.submit(reply)["question"]
        self.assertEqual(self.submit()["question"], second)
        self.assertLess(second["variants"], first["variants"])
        path = self.out / "question-2.json"
        state = json.loads(path.read_bytes())
        state["answers"][0][0] = [3,4,5,6]
        path.write_text(json.dumps(state))
        self.assertEqual(self.submit()["status"], "rejected")

    def test_control_is_not_a_source_of_questions(self):
        self.job["examples"] = self.job["examples"][:1]
        first = self.submit()
        self.out = self.root / "other"
        self.job["control"] = [[[77,88,1,2],123456789]]
        self.assertEqual(first, self.submit())
        self.assertNotIn("123456789", (self.out / "question-1.json").read_text())

    def test_three_inputs_and_repeated_operations(self):
        examples = [([5,2,7],21), ([3,1,2],4), ([8,3,4],20)]
        t = build.infer(3, examples)
        self.assertEqual(build.value(t, [9,5,8]), 32)
        src = build.sources(("*", 0, ("*", 1, 2)), 3, "python")
        self.assertEqual(src["parts.py"].count("def multiply"), 1)
        self.assertIn("multiply(a, multiply(b, c))", src["calculation.py"])

    def test_impossible_or_invalid_orders_never_reach_sandbox(self):
        with patch("mixed.checked_boundary") as boundary:
            self.job["examples"] = [[[0,0,0,0], 1]]
            self.assertEqual(self.submit()["reason"], "no_rule")
            for invalid in ([[0,0,0,101],1], [[0,0,0,0],False], [[True,0,0,0],1],
                            [[0,0,0],0], [[0,0,0,0],2**31], self.job["control"][0]):
                self.job["examples"] = [invalid]
                self.assertEqual(self.submit()["status"], "rejected")
            self.job["examples"] = [[[1,2,3,4],1]]
            self.job["inputs"][1] = "x);bad"
            self.assertEqual(self.submit()["status"], "rejected")
            boundary.assert_not_called()

    def test_project_receipt_and_private_control(self):
        seen = []
        def calculate(boundary, lang, payload, parse):
            self.assertEqual(set(payload), {"language", "program", "tests"})
            self.assertEqual(len(payload["program"]), 2)
            tests = payload["tests"]
            self.assertTrue(all(name == "calculate" for name, args in tests))
            seen.append((lang, len(tests)))
            values = [a*b+c-d for _, (a,b,c,d) in tests]
            return parse(b"ready\n"+json.dumps(values).encode())

        with patch("mixed.checked_boundary"), patch("mixed.invoke", calculate):
            report = self.submit()
            self.assertEqual(report["status"], "passed")
            self.assertEqual(self.submit()["status"], "closed")
        self.assertEqual(seen, [("python",3),("kotlin",3),("python",2),("kotlin",2)])
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(report, json.loads(z.read("receipt.json")))
            self.assertNotIn("control", json.loads(z.read("examples.json")))
            self.assertIn("python/main.py", z.namelist())
            self.assertIn("kotlin/Main.kt", z.namelist())
            self.assertNotIn(b"17, 5, 3, 4", b"".join(z.read(n) for n in z.namelist()))
            name, files = project.selection(z.read("project.json"))
            rev = project.describe(name, files, {k:z.read(k) for k in files})[1]
            self.assertEqual(report["revision"], rev)

    def test_control_cannot_rescue_or_tune_a_failed_build(self):
        self.job["control"][0][1] = 100
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25]]*2 + [[84,0]]*2) as run:
            self.assertEqual(self.submit()["status"], "mismatch")
            self.assertEqual(self.submit()["status"], "closed")
            self.assertEqual(run.call_count, 4)
        self.assertFalse(self.archive.exists())

    def test_no_control_after_open_failure(self):
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25], [0,19,25]]) as run:
            report = self.submit()
            self.assertEqual(report["status"], "mismatch")
            self.assertNotIn("control", report)
            self.assertEqual(run.call_count, 2)
        self.assertFalse(self.archive.exists())
