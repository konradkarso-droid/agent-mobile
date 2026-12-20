"""Проверки объявлений без запуска кода проекта."""

import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import interface_check
import project


class ContractTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for src in (project.HERE / "example").iterdir():
            if src.is_file():
                shutil.copyfile(src, self.root / src.name)
        self.manifest = self.root / "project.json"
        self.path = self.root / "contract.json"
        self.spec = json.loads(self.path.read_text())

    def check(self):
        self.path.write_text(json.dumps(self.spec))
        return project.inspect_project(self.manifest, self.path.name)

    def test_example_and_separate_requirements(self):
        report = self.check()
        self.assertEqual(report["status"], "declarations_match", report)
        self.assertFalse(report["contract"]["executed"])
        self.assertNotIn("Мир", json.dumps(report, ensure_ascii=False))
        self.spec.update(output="boolean", examples=[[["Мир"], True]])
        changed = self.check()
        self.assertEqual(changed["status"], "mismatch")
        self.assertEqual(changed["revision"], report["revision"])
        self.assertNotEqual(report["contract"]["sha256"], changed["contract"]["sha256"])
        for check in changed["contract"]["checks"].values():
            self.assertEqual(check["status"], "mismatch")

    def test_stale_before_workers(self):
        with patch.object(project, "inspect_language") as worker:
            (self.root / "greeting.py").write_text("raise RuntimeError")
            self.assertEqual(self.check()["status"], "stale")
            worker.assert_not_called()

    def test_scope_and_examples(self):
        with patch.object(project, "inspect_language") as worker:
            for changes in (dict(project="other"), dict(kotlin=self.spec["python"]),
                            dict(python=dict(path="../other.py", name="greet")),
                            dict(inputs=["int"]), dict(examples=[]),
                            dict(examples=[[["a"], "b"], [["a"], "c"]]),
                            dict(examples=[[[True], "wrong"]]),
                            dict(output="boolean", examples=[[["a"], 1]])):
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    self.path.write_text(json.dumps({**self.spec, **changes}))
                    project.inspect_project(self.manifest, self.path.name)
            with self.assertRaises(ValueError):
                project.inspect_project(self.manifest, "../contract.json")
            worker.assert_not_called()

    def test_overloads_and_unknown_types(self):
        kt = b"""fun greet(s: String) = s
fun greet(b: Boolean): Boolean = b
private fun hidden(): Boolean = false
fun ext(s: String?): String = "x"
suspend fun waitNow(): String = "x"
fun simple(x: Boolean, s: String): String = s
"""
        py = b"""raise RuntimeError("no execution")
def greet(s): return s
class Nested:
    def hidden(self: str) -> str: pass
async def future(x: str) -> str: return x
def gen() -> str: yield 'a'
def simple(x: bool, s: str) -> str: return s
"""
        items = []
        for lang, data in [("kotlin", kt), ("python", py)]:
            path = self.spec[lang]["path"]
            entry = project.inspect_language(lang, {path: data})[path]
            self.assertEqual(entry["status"], "parsed", entry)
            items.append(dict(path=path, **entry))
            for fn in entry["functions"]:
                if fn["name"] == "simple":
                    self.assertEqual(fn["signature"], ["boolean", "text", "text"])
                elif fn["name"] != "greet":
                    self.assertIsNone(fn["signature"])
        checks = interface_check.compare(self.spec, items)["checks"]
        self.assertEqual(checks["kotlin"]["status"], "ambiguous")
        self.assertEqual(checks["python"]["status"], "unsupported")
        self.spec["python"]["name"] = "missing"
        self.assertEqual(interface_check.compare(self.spec, items)["checks"]["python"]["status"], "missing")

    def test_missing_tool(self):
        with patch("shutil.which", return_value=None):
            data = self.check()
        self.assertEqual(data["status"], "incomplete")
        self.assertEqual(data["contract"]["checks"]["kotlin"]["status"], "tool_missing")
        self.assertEqual(data["contract"]["checks"]["python"]["status"], "match")


if __name__ == "__main__":
    unittest.main()
