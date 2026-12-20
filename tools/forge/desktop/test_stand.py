"""Проверки заказа. FORGE_STAND указывает на подготовленный local-agent-stand."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import stand
from verify_order import verify

ROOT = os.getenv("FORGE_STAND")
SAMPLE = stand.HERE / "order.json"


class OrderTest(unittest.TestCase):
    def setUp(self):
        self.job = stand.read_order(SAMPLE)

    def test_bad_orders(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "job"
            for change in (dict(extra=1), dict(alphabet="a;"), dict(steps=True),
                           dict(budget=50001), dict(tests=[]), dict(rules="a"),
                           dict(id="../tmp"), dict(tests=[["a", "b"]] * 2)):
                path.write_text(json.dumps({**self.job, **change}))
                with self.assertRaises(ValueError):
                    stand.read_order(path)
            for raw in ('{"id":"a",' + SAMPLE.read_text()[1:], " " * 4097):
                path.write_text(raw)
                with self.assertRaises(ValueError):
                    stand.read_order(path)

    def test_controls_are_independent(self):
        data = dict(self.job, program="dadccbbxxd")
        self.assertEqual(verify(data), dict(initial=True, passed=3, total=3))
        self.assertEqual(verify(dict(data, tests=[["b", "b"]])), dict(initial=True, passed=0, total=1))
        self.assertFalse(verify(dict(data, goal="dxca"))["initial"])
        for program in ("dd", "dd" * 5):
            with self.assertRaises(ValueError):
                verify(dict(data, program=program))

    def test_bad_worker_responses(self):
        with patch.object(stand, "command", return_value=["test"]), patch("subprocess.run") as proc:
            for stdout in (b"ready\n", b"ready\n{}\n", b'{"initial":true,"passed":3,"total":3}',
                           b'ready\n{"initial":true,"passed":1,"total":1}',
                           b'ready\n{"initial":1,"passed":3,"total":3}'):
                proc.return_value = subprocess.CompletedProcess([], 0, stdout)
                with self.assertRaises(ValueError):
                    stand.check_program(None, self.job, "")

    @unittest.skipUnless(stand.JAR.exists(), "Сначала выполните build.sh")
    def test_real_search(self):
        status, nodes, program = stand.solve(self.job)
        self.assertEqual((status, program), ("MATCH", "dadccbbxxd"))
        self.assertTrue(0 < nodes <= self.job["budget"])
        self.assertEqual(stand.solve(dict(self.job, budget=2)), ("BUDGET", 2, ""))
        self.assertEqual(stand.solve(dict(self.job, steps=0))[0], "EXHAUSTED")


@unittest.skipUnless(ROOT, "Нужен FORGE_STAND")
class StandTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(ROOT).resolve()
        self.app = root / ".stand/Sandbox/prostranstvo/app"
        journal = stand.module(root / "journal.py", stand.JOURNAL_SHA)
        self.journal = journal.Journal(Path(tmp.name) / "journal.sqlite3")
        self.job = stand.read_order(SAMPLE)
        self.boundary = stand.module(self.app / "model_sandbox.py", stand.BOUNDARY_SHA)
        self.assertEqual(stand.fingerprint(self.boundary.SEAL), stand.SEAL_SHA)

    def submit(self):
        return stand.run(self.job, self.journal, self.app)

    def test_actual_boundary(self):
        if self.boundary.check() is None:
            self.assertEqual(self.submit()["state"], "done")
        else:
            with patch.object(stand, "solve") as core:
                self.assertEqual(self.submit()["state"], "refused")
                core.assert_not_called()
        self.assertTrue(self.submit()["replay"])

    @unittest.skipUnless(shutil.which("bwrap"), "Нужен Bubblewrap")
    def test_only_worker_mount_changes(self):
        original = self.boundary.command(SAMPLE, script=True)
        args = stand.command(self.boundary, SAMPLE)
        original[original.index(str(self.boundary.SERVE))] = str(stand.WORKER)
        self.assertEqual(args, original)

    def test_missing_boundary(self):
        with patch.object(stand, "solve") as core:
            self.assertEqual(stand.run(self.job, self.journal, SAMPLE.parent)["state"], "refused")
            core.assert_not_called()

    def test_incomplete_is_never_restarted(self):
        key = "forge-" + self.job["id"]
        with patch.object(stand, "module", side_effect=KeyboardInterrupt):
            self.assertEqual(self.submit()["state"], "stopped")
        self.journal.finish(key, "running", None)
        with patch.object(stand, "module") as loader:
            self.assertEqual(self.submit()["state"], "unknown")
            loader.assert_not_called()

    def simulate(self, result):
        with patch.object(stand, "module", return_value=self.boundary), \
                patch.object(self.boundary, "check", return_value=None), \
                patch.object(stand, "check_program", side_effect=result) as worker:
            receipt = self.submit()
            self.assertTrue(self.submit()["replay"])
            worker.assert_called_once()
            self.job["budget"] -= 1
            with self.assertRaises(ValueError):
                self.submit()
            return receipt

    def test_simulated_success(self):
        receipt = self.simulate(lambda _, job, program: verify(dict(job, program=program)))
        self.assertEqual(receipt["state"], "done")
        self.assertEqual(json.loads(receipt["text"])["passed"], 3)

    def test_simulated_mismatch(self):
        self.job["tests"] = [["b", "b"]]
        receipt = self.simulate(lambda _, job, program: verify(dict(job, program=program)))
        self.assertEqual(receipt["state"], "mismatch")
        self.assertNotIn("program", json.loads(receipt["text"]))

    def test_simulated_timeout(self):
        self.assertEqual(self.simulate(subprocess.TimeoutExpired("worker", 10))["state"], "timeout")


if __name__ == "__main__":
    unittest.main()
