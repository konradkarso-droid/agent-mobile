"""После tools/code-spectrum/run.sh --build-inventory. Модель и сеть не нужны."""

import json
from collections import Counter
from random import Random
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import project
import queue_mirror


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

    def test_zoom_both_languages_then_only_one_file(self):
        self.kt.write_text("""fun start(x: String): String {
    fun nested() = hidden()
    // fake()
    return part(x)
}
fun part(x: String): String {
    if (x == "") throw IllegalArgumentException()
    return x
}
""")
        self.py.write_text("""raise RuntimeError('not executed')
def start(x: str) -> str:
    def nested(): return hidden()
    # fake()
    return part(x)
def part(x: str) -> str:
    if x == "": raise ValueError()
    return x
""")
        self.manifest.write_text(json.dumps(self.config))
        self.assertEqual("ambiguous", project.zoom(self.manifest, "start")["status"])
        for lang, path, line in (("kotlin", "A.kt", 4), ("python", "B.py", 5)):
            report = project.zoom(self.manifest, "start", language=lang)
            self.assertFalse(report["executed"])
            edge = report["edges"][0]
            self.assertEqual("possible", edge["resolution"])
            self.assertEqual(line, edge["site"]["line"])
            self.assertEqual(path, edge["target"]["path"])
            self.assertEqual(6, edge["target"]["line"])
            self.assertNotIn("hidden", str(report))
            self.assertNotIn("fake", str(report))
            with patch("project.inspect_language", wraps=project.inspect_language) as read:
                detail = project.zoom(self.manifest, "part", path=path, line=6, revision=report["revision"])
                self.assertEqual([path], list(read.call_args.args[1]))
                self.assertEqual(1, read.call_count)
            self.assertEqual(["text", "text"], detail["signature"])
            marks = [(site["line"], site["kind"]) for site in detail["sites"]]
            for mark in ((7, "branch"), (7, "raise"), (8, "return")):
                self.assertIn(mark, marks)
        self.py.write_text("def part(): pass")
        with patch("project.inspect_language", side_effect=AssertionError):
            self.assertEqual({"status": "stale"}, project.zoom(self.manifest, "part", path="A.kt",
                                                             line=6, revision=report["revision"]))

    def test_zoom_cycles_unknown_members_homonyms_and_limits(self):
        self.py.write_text("def a(): b(); other.a(); dup()\ndef b(): a()\ndef dup(): pass\ndef dup(): pass")
        self.manifest.write_text(json.dumps(dict(self.config, languages=["python"], files=["B.py"])))
        data = project.zoom(self.manifest, "a")
        self.assertEqual(["possible", "unknown", "ambiguous", "possible"],
                         [edge["resolution"] for edge in data["edges"]])
        self.assertFalse(data["limited"])
        self.py.write_text("def a():\n" + "    b()\n" * 100)
        data = project.zoom(self.manifest, "a")
        self.assertTrue(data["limited"])
        self.assertEqual(32, len(data["edges"]))
        with self.assertRaises(ValueError):
            project.zoom(self.manifest, "a", path="B.py", line=1)
        for raw in ("-1:branch", "33:bogus", "10:call:@@", "1:raise:extra"):
            with self.assertRaises(ValueError):
                project.parse_sites(raw)


class QueueMirrorTest(unittest.TestCase):
    """Снимки учебной очереди. Никакого запуска проекта или восстановления задания."""

    def setUp(self):
        self.job = queue_mirror.Job("project", "report", "v2")

    def read(self, *receipts, closed=True, complete=True):
        return queue_mirror.compare(queue_mirror.Snapshot(self.job, receipts, closed, complete),
                             expected=7, usual="worker", allowed=frozenset({"worker", "local"}))

    def test_only_a_closed_complete_window_can_show_a_missed_start(self):
        self.assertEqual(self.read().status, "missed")
        self.assertEqual(self.read(closed=False).status, "pending")
        self.assertEqual(self.read(complete=False).status, "unknown")
        self.assertEqual(self.read(queue_mirror.Receipt(self.job, "x", "worker", None)).status, "unfinished")

    def test_another_route_needs_permission_and_the_right_result(self):
        for route, result, status in (("worker", 7, "match"), ("local", 7, "alternative"),
                                      ("local", 0, "wrong_result"), ("other", 7, "unexpected_route"),
                                      ("worker", True, "unknown")):
            with self.subTest(route=route, result=result):
                self.assertEqual(self.read(queue_mirror.Receipt(self.job, "a", route, result)).status, status)

    def test_conflicting_receipts_are_not_evidence_for_repair(self):
        first = queue_mirror.Receipt(self.job, "a", "worker", 7)
        conflict = queue_mirror.Receipt(self.job, "a", "worker", 8)
        self.assertEqual(self.read(first, first).launches, 1)
        self.assertIsNone(self.read(first, conflict).launches)
        self.assertIsNone(self.read(first, queue_mirror.Receipt(self.job, "", "local", 7)).launches)
        self.assertIsNone(self.read(first, complete=False).launches)

    def test_schedules(self):
        # Во всех случаях одна и та же выдача возможна и при двух
        # запусках. Вмешиваем старый результат, соседей и повторы чтения.
        rng = Random(42)
        foreign = [queue_mirror.Job("other", "report", "v2"), queue_mirror.Job("project", "report", "v1"),
                   queue_mirror.Job("project", "another", "v2")]
        results = Counter()
        for starts in range(3):
            for _ in range(1000):
                events = [queue_mirror.Receipt(job, "0", "worker", 7) for job in foreign]
                routes = [rng.choice(("worker", "local")) for _ in range(starts)]
                for n, route in enumerate(routes):
                    event = queue_mirror.Receipt(self.job, str(n), route, 7)
                    events.extend([event] * rng.randint(1, 4))
                rng.shuffle(events)
                finding = self.read(*events)
                expected = {0: "missed", 2: "duplicate"}.get(starts)
                if starts == 1:
                    expected = "match" if routes[0] == "worker" else "alternative"
                # Два простых способа обмануться на тех же данных.
                own = [entry for entry in events if entry.job == self.job]
                if starts == 2 and own[-1].result == 7:
                    results["hidden_by_result"] += 1
                if starts == 1 and len(own) > 1:
                    results["false_by_rows"] += 1
                self.assertEqual((finding.status, finding.launches), (expected, starts))
                results[finding.status] += 1
        self.assertEqual(results["missed"], 1000)
        self.assertEqual(results["duplicate"], 1000)
        self.assertEqual(results["match"] + results["alternative"], 1000)
        self.assertGreater(min(results["match"], results["alternative"]), 0)
        self.assertEqual(results["hidden_by_result"], 1000)
        self.assertGreater(results["false_by_rows"], 0)
        print("F33 queue", dict(results))


if __name__ == "__main__":
    unittest.main()
