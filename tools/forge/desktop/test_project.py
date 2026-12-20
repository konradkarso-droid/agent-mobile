"""После tools/code-spectrum/run.sh --build-inventory. Модель и сеть не нужны."""

import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import project


class ProjectTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.manifest = self.root / "project.json"
        self.kt = self.root / "A.kt"
        self.py = self.root / "B.py"
        self.kt.write_bytes(b'// fun fake() {}\r\nfun same(first: Int) = first\r\n')
        self.py.write_text('raise RuntimeError("must never be run")\n'
                           'async def same(x, *, y=0): return x + y\n')
        self.config = dict(project="две части", languages=["python", "kotlin"], files=["B.py", "A.kt"])

    def read(self, **changes):
        self.manifest.write_text(json.dumps({**self.config, **changes}))
        return project.inspect_project(self.manifest)

    def test_mixed_same_name_separate_functions(self):
        report = self.read()
        self.assertEqual(report["status"], "parsed", report)
        a, b = report["files"]
        self.assertEqual([a["language"], b["language"]], ["kotlin", "python"])
        self.assertEqual(a["functions"], [dict(name="same", line=2, parameters=1)])
        self.assertEqual(b["functions"], [dict(name="same", line=2, parameters=2)])
        self.assertNotEqual(a["sha256"], b["sha256"])

    def test_kotlin_only(self):
        with patch("subprocess.run", wraps=subprocess.run) as run:
            data = self.read(files=["A.kt"], languages=["kotlin"])
            run.assert_called_once()
        self.assertEqual(data["languages"], ["kotlin"])
        self.assertEqual(data["status"], "parsed", data)

    def test_python_only_and_revision(self):
        (self.root / "C.py").write_text("# def hidden(): pass\n")
        with patch("shutil.which", side_effect=AssertionError):
            data = self.read(files=["C.py", "B.py"], languages=["python"])
            self.assertEqual(data["status"], "parsed", data)
            self.assertEqual(data["files"][1]["functions"], [])
            rev = data["revision"]
            self.assertEqual(rev, self.read(files=["B.py", "C.py"], languages=["python"])["revision"])
            self.py.write_text("def changed(): pass")
            self.assertNotEqual(rev, self.read(files=["B.py", "C.py"], languages=["python"])["revision"])

    def test_reject_before_source_read(self):
        for changes in (dict(languages=["rust"]), dict(languages=["kotlin"]), dict(files=["C.kt"]),
                        dict(files=["A.kt", "B.py", "X.c"]), dict(files=["A.kt", "../B.py"]),
                        dict(files=["/a.kt", "B.py"]), dict(files=["A.kt", "A.kt", "B.py"]),
                        dict(languages=[]), dict(languages=["python", "kotlin", "python"]),
                        dict(files=["A.kt", "x//B.py"]), dict(command="build")):
            with self.subTest(changes=changes), patch.object(project, "read_file", wraps=project.read_file) as read:
                with self.assertRaises(ValueError):
                    self.read(**changes)
                self.assertEqual(read.call_count, 1)

    def test_no_links_and_file_limit(self):
        (self.root / "link").symlink_to(self.root, target_is_directory=True)
        (self.root / "alias.py").symlink_to(self.py)
        with patch.object(project, "inspect_language") as worker:
            for path in ("link/B.py", "alias.py"):
                with self.assertRaises(OSError):
                    self.read(files=["A.kt", path])
            self.py.write_bytes(b"x" * (project.FILE_BYTES + 1))
            with self.assertRaises(ValueError):
                self.read()
            worker.assert_not_called()

    def test_missing_tool_keeps_independent_result(self):
        with patch("shutil.which", return_value=None):
            data = self.read()
        self.assertEqual(data["status"], "incomplete")
        self.assertEqual([f["status"] for f in data["files"]], ["tool_missing", "parsed"])

    def test_broken_file_of_each_language(self):
        (self.root / "C.kt").write_text("fun bad( {")
        (self.root / "D.py").write_text("def ???")
        data = self.read(files=["C.kt", "B.py", "D.py", "A.kt"])
        self.assertEqual(data["status"], "incomplete")
        self.assertEqual([f["status"] for f in data["files"]],
                         ["parsed", "parsed", "syntax_error", "syntax_error"])

    def test_timeout_and_incomplete_worker_reply(self):
        with patch("subprocess.run", side_effect=subprocess.TimeoutExpired("worker", 30)):
            data = self.read()
            self.assertEqual(data["status"], "incomplete")
            self.assertEqual(data["files"][1]["status"], "timeout")
        for raw in (b"", b"0\t1\n", b"0\t0\n0\t0\n", b"0\t-1\n"):
            with patch("subprocess.run", return_value=subprocess.CompletedProcess([], 0, raw)):
                data = self.read(files=["B.py"], languages=["python"])
                self.assertEqual(data["files"][0]["status"], "failed")


if __name__ == "__main__":
    unittest.main()
