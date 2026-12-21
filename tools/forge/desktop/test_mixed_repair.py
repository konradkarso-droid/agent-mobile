"""Открытый синтез и отказы. Реальный запуск обеих сторон проверяет accept_mixed."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import mixed
import mixed_repair as edit
import mixed_worker
import project


class EditTest(unittest.TestCase):
    def test_only_expression(self):
        cases = [[["a"], "a!"], [[""], "!"]]
        for lang, header, expr in (("python", "def f(x: str) -> str:\r\n    return ", 'f"{x}!"'),
                                   ("kotlin", "fun f(x: String): String = ", '"${x}!"')):
            prefix = "\ufeff" + header
            src = (prefix + "x  \r\n").encode()
            actual = edit.propose(lang, "f", src, cases)
            self.assertEqual(actual, (prefix + expr + "  \r\n").encode())
            self.assertIsNone(edit.propose(lang, "f", actual, cases))
            self.assertIsNone(edit.propose(lang, "other", src, cases))

    def test_unavailable(self):
        src = b'def f(x: str) -> str:\n    return x'
        for rows in ([[["a"], "aa"]],
                     [[["x"], "?"], [[""], "!"]], [[["a", "b"], "a"]]):
            self.assertIsNone(edit.propose("python", "f", src, rows))
        for suffix in (b" # keep", b"\nprint(0)", b"; pass"):
            self.assertIsNone(edit.propose("python", "f", src + suffix, [[["x"], "x!"], [[""], "!"]]))

    def test_one_input_separates_every_placement(self):
        for repeated in ("a", "x", "ё", "👋"):
            for count in (1, 2, 5):
                pad = repeated * count
                rows = [[[x], "[" + pad + x + "]"] for x in ("", repeated, repeated * 2)]
                question = edit.frame(rows)
                self.assertIsInstance(question, edit.Question)
                self.assertNotIn(question.value, [row[0][0] for row in rows])
                for i in range(count + 1):
                    left, right = "[" + pad[:i], pad[i:] + "]"
                    answer = left + question.value + right
                    self.assertEqual(edit.frame(rows + [[[question.value], answer]]), (left, right))

    def test_limit_no_slot_for_question(self):
        self.assertIsNone(edit.frame([[["a" * i], "a" * (i + 1)] for i in range(16)]))

    def test_literals(self):
        literal = '{f()} " $x \\ \n'
        src = b'def f(x: str) -> str:\n    return x'
        proposal = edit.propose("python", "f", src, [[["X"], literal + "X"], [[""], literal]])
        mixed_worker.python_tree(proposal.decode(), "f")
        self.assertIn("{{f()}}", proposal.decode())
        self.assertIn(r"\$x", edit.template("kotlin", "x", literal, ""))

    def test_boolean(self):
        self.assertEqual(edit.propose("kotlin", "f", b"fun f(b: Boolean): Boolean = b", [[[True], False]]),
                         b"fun f(b: Boolean): Boolean = !b")
        self.assertIsNone(edit.propose("kotlin", "f", b"fun f(b: Boolean): Boolean = b",
                                       [[[True], False], [[False], False]]))


class PlanTest(unittest.TestCase):
    def setUp(self):
        self.snapshot = project.read_snapshot(project.HERE / "example/project.json", "contract.json")
        self.spec = self.snapshot[-1]
        self.open = self.spec["examples"]
        self.all = self.open + [[["hidden"], "Привет, hidden!"]]
        self.good = [r[1] for r in self.open]
        self.bad = [self.good[0], "wrong"]

    def test_question_does_not_read_control(self):
        self.spec["examples"] = [[["a"], "aa"], [["aa"], "aaa"]]
        for secret in ("ax", "xa"):
            with patch("mixed.observe", return_value=dict(kotlin=["aa", "aaa"], python=["a", "aa"])) as observe:
                result = mixed.attempt(None, self.snapshot, self.spec["examples"] + [[["x"], secret]])
                self.assertEqual(result["status"], "stopped")
                self.assertEqual(result["reason"], "needs_example")
                self.assertEqual(result["question"], dict(inputs=["x"], output="text"))
                self.assertNotIn("repair", result)
                self.assertNotIn(json.dumps(secret), json.dumps(result))
                self.assertEqual(observe.call_count, 1)
                self.assertEqual(observe.call_args.args[-1], self.spec["examples"])

    def test_both_fail(self):
        with patch("mixed.observe", return_value=dict(kotlin=self.bad, python=self.bad)), \
                patch("mixed_repair.propose") as propose:
            report = mixed.attempt(None, self.snapshot, self.all)
            self.assertEqual(report["reason"], "both_failed")
            propose.assert_not_called()
            self.assertNotIn("repair", report)

    def test_control_cannot_start_search(self):
        responses = [dict(kotlin=self.good.copy(), python=self.good.copy()),
                     dict(kotlin=["Привет, hidden!"], python=["bad"])]
        with patch("mixed.observe", side_effect=responses), patch("mixed_repair.propose") as propose:
            report = mixed.attempt(None, self.snapshot, self.all)
            self.assertEqual(report["reason"], "control_only")
            propose.assert_not_called()
            self.assertNotIn("hidden", json.dumps(report))

    def test_one_proposal_and_witness_first(self):
        self.snapshot[2]["greeting.py"] = b"def greet(name: str) -> str:\n    return name"
        replay = [self.good[1], self.good[0], "Привет, hidden!"]
        responses = [dict(kotlin=self.good, python=self.bad), dict(kotlin=replay, python=replay[:2] + ["bad"])]
        with patch("mixed.observe", side_effect=responses) as observe, \
                patch("mixed_repair.propose", wraps=edit.propose) as propose:
            report = mixed.attempt(None, self.snapshot, self.all)
            self.assertEqual(propose.call_count, 1)
            self.assertEqual(propose.call_args.args[-1], self.open)
            self.assertEqual(observe.call_args.args[-1][0], self.open[1])
            self.assertEqual(report["witness"], 2)
            self.assertEqual(report["reason"], "recheck_failed")
            self.assertNotIn("repair", report)
            self.assertNotIn("hidden", json.dumps(report))

    def test_changed_control_discards_proposal(self):
        with tempfile.TemporaryDirectory() as tmp:
            controls = Path(tmp) / "control.json"
            controls.write_bytes((project.HERE / "controls.json").read_bytes())

            def simulate(*args):
                controls.write_text("{}")
                return dict(status="passed", repair={"source": "obsolete"})

            with patch("stand.module") as boundary, patch("stand.fingerprint", return_value=mixed.stand.SEAL_SHA), \
                    patch("mixed.attempt", side_effect=simulate):
                boundary.return_value.check.return_value = None
                result = mixed.check(Path(tmp), project.HERE / "example/project.json", "contract.json",
                                     controls, repair=True)
            self.assertEqual(result, dict(status="stale"))
