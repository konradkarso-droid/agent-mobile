"""Приёмка на настоящем стенде. Независимые примеры, без пропуска при отказе Sandbox."""

import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest

import mixed
import project


class BehaviorTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        shutil.copytree(project.HERE / "example", self.root / "sample")
        self.manifest = self.root / "sample/project.json"
        self.controls = self.root / "controls.json"
        shutil.copyfile(project.HERE / "controls.json", self.controls)

    def verify(self, status):
        result = mixed.check(Path(os.environ["FORGE_STAND"]), self.manifest, "contract.json", self.controls)
        print(self._testMethodName, result, flush=True)
        self.assertEqual(status, result["status"])
        return result

    def change(self, py=None, kt=None, spec_changes=None, hidden=None):
        for filename, code in (("Greeting.kt", kt), ("greeting.py", py)):
            if code:
                (self.manifest.parent / filename).write_text(code, encoding="utf-8")
        path = self.manifest.parent / "contract.json"
        spec = json.loads(path.read_bytes())
        spec.update(spec_changes or {}, revision=project.inspect_project(self.manifest)["revision"])
        path.write_text(json.dumps(spec))
        sha = project.inspect_project(self.manifest, path.name)["contract"]["sha256"]
        self.controls.write_text(json.dumps(dict(contract=sha, examples=hidden or json.loads(
            self.controls.read_bytes())["examples"])))

    def test_example(self):
        result = self.verify("passed")
        for group in ("open", "control"):
            self.assertEqual(result[group], dict(kotlin=2, python=2, total=2, different=0, both_wrong=0))

    def test_boolean(self):
        self.change("def greet(x: bool) -> bool:\n    return not x",
                    "fun greet(x: Boolean): Boolean = !x",
                    dict(inputs=["boolean"], output="boolean", examples=[[[True], False]]), [[[False], True]])
        self.verify("passed")

    def test_same_bug(self):
        self.change('def greet(name: str) -> str:\n    return "?" if name == "Ёж 🦔" else f"Привет, {name}!"',
                    'fun greet(name: String): String = if (name == "Ёж 🦔") "?" else "Привет, $name!"')
        result = self.verify("mismatch")
        self.assertEqual(result["open"]["kotlin"], 2)
        self.assertEqual(result["open"]["python"], 2)
        self.assertEqual(result["control"], dict(kotlin=1, python=1, total=2, different=0, both_wrong=1))

    def test_python_bug(self):
        self.change(py='def greet(name: str) -> str:\n    return "?" if name == "Ёж 🦔" else f"Привет, {name}!"')
        result = self.verify("mismatch")
        self.assertEqual(result["open"]["python"], 2)
        self.assertEqual(result["control"], dict(kotlin=2, python=1, total=2, different=1, both_wrong=0))

    def test_kotlin_call(self):
        self.change(kt='fun greet(name: String): String = name.uppercase()')
        self.assertEqual(self.verify("unsupported")["language"], "kotlin")


if __name__ == "__main__":
    unittest.main(verbosity=2)
