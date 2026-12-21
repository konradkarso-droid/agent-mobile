"""Проверки протокола и допуска. Исходники кандидатов здесь не запускаются."""

import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch, Mock

import mixed
import mixed_worker
import project


class MixedTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        shutil.copytree(project.HERE / "example", self.root / "sample")
        self.manifest = self.root / "sample/project.json"
        self.controls = project.HERE / "controls.json"
        self.snapshot = project.read_snapshot(self.manifest, "contract.json")

    def test_answer(self):
        for bad in [b"ready\n[1]", b"ready\n[false, true]", b"ready\n[false]\nx", b"[false]", b"ready\n{}"]:
            with self.assertRaises(ValueError):
                mixed.parse(bad, 1, "boolean")
        self.assertEqual(mixed.parse(b"ready\n[false]", 1, "boolean"), [False])
        for x in ("", "Ёж 🦔", "a\tb\nc", True, False):
            self.assertEqual(mixed_worker.decode(mixed_worker.encode(x)), x)

    def test_disjoint_and_bound(self):
        ctrl = mixed.read_controls(self.controls)
        digest = ctrl["contract"]
        for bad in [dict(ctrl, contract="0"*64), dict(ctrl, examples=[]),
                    dict(ctrl, examples=[[[""], "other"]]), dict(ctrl, examples=[[[True], "x"]])]:
            with self.assertRaises(ValueError):
                mixed.cases(self.snapshot, digest, bad)

    def test_python_rejects_side_effects(self):
        for expr in ("print(x)", "x.__class__", "x[0]", "f'{x:100000}'", "x * 10000"):
            with self.assertRaises(ValueError):
                mixed_worker.python_tree("def f(x: str) -> str:\n    return " + expr, "f")
        mixed_worker.python_tree("def f(x: str) -> str:\n    return f'{x}'", "f")

    def test_no_launch_without_boundary(self):
        with patch("stand.module") as boundary, patch("stand.fingerprint", return_value=mixed.stand.SEAL_SHA), \
                patch("mixed.execute") as execute:
            boundary.return_value.check.return_value = "blocked"
            result = mixed.check(self.root, self.manifest, "contract.json", self.controls)
            self.assertEqual("blocked", result["status"])
            execute.assert_not_called()

    def test_stale_after_observation(self):
        def observe(boundary, language, target, sources, inputs, kind):
            if language == "python":
                (self.manifest.parent / target["path"]).write_text("")
            return ["Привет, " + row[0] + "!" for row in inputs]

        boundary = Mock()
        boundary.check.return_value = None
        with patch("stand.module", return_value=boundary), patch("stand.fingerprint", return_value=mixed.stand.SEAL_SHA), \
                patch("mixed.execute", side_effect=observe):
            result = mixed.check(self.root, self.manifest, "contract.json", self.controls)
            self.assertEqual(dict(status="stale"), result)
