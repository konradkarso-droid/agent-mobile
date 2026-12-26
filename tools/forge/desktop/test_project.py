"""После tools/code-spectrum/run.sh --build-inventory. Модель и сеть не нужны."""

import json
import multiprocessing
import os
from collections import Counter
from random import Random
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import project
import queue_mirror
from queue_observation import Window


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

    def test_cloud_distinguishes_owners_languages_and_returns_to_each_call(self):
        self.py.write_text("""raise RuntimeError('не запускать')
class Book:
    def save(self): store()
class Photo:
    def save(self): compress()
def twice(): Book().save(); Book().save()
def once(): Photo().save()
def another(): Book().save()
def unknown(obj): obj.save()
""")
        self.kt.write_text("""class Book { fun save() = store() }
class Photo { fun save() = compress() }
fun once() = Photo().save()
fun another() = Book().save()
""")
        self.manifest.write_text(json.dumps(self.config))
        report = project.zoom(self.manifest, "save", cloud=True)
        self.assertEqual("ambiguous", report["status"])
        keys = {(a["language"], a["name"]): a["key"] for a in report["matches"]}
        self.assertEqual(4, len(set(keys.values())))
        self.assertNotIn("incoming", report)
        rev = report["revision"]
        for lang in ("python", "kotlin"):
            with self.subTest(lang=lang):
                book = project.zoom(self.manifest, "save", cloud=True, language=lang,
                                    revision=rev, key=keys[lang, "Book.save"])
                self.assertFalse(book["executed"])
                self.assertEqual(["store"], [e["site"]["name"] for e in book["outgoing"]])
                origins = [e["origin"]["name"] for e in book["incoming"]]
                self.assertEqual((["twice", "twice"] if lang == "python" else []) + ["another"], origins)
                for edge in book["incoming"]:
                    self.assertEqual("possible", edge["resolution"])
                    self.assertEqual(book["function"], edge["target"])
                    self.assertEqual(lang, edge["origin"]["language"])
                if lang == "python":
                    first, second = book["incoming"][:2]
                    self.assertEqual(first["site"], second["site"])
                    self.assertNotEqual(first["slot"], second["slot"])
                    caller = project.zoom(self.manifest, "twice", cloud=True, revision=rev,
                                          key=second["origin"]["key"], language=lang)
                    self.assertEqual(second, caller["outgoing"][second["slot"] - 1])
        self.assertEqual("unknown", project.zoom(self.manifest, "Photo.save", cloud=True, revision=rev,
                                                key=keys["python", "Book.save"], language="python")["status"])

    def test_cloud_does_not_assign_ambiguous_or_incomplete_mentions(self):
        self.py.write_text("def save(): a()\ndef caller(): save()\n")
        other = self.root / "C.py"
        other.write_text("def save(): b()\n")
        self.manifest.write_text(json.dumps(dict(self.config, languages=["python"], files=["B.py", "C.py"])))
        def cloud(name, **kwargs):
            return project.zoom(self.manifest, name, cloud=True, **kwargs)
        report = cloud("save")
        rev = report["revision"]
        self.assertEqual("ambiguous", cloud("caller")["outgoing"][0]["resolution"])
        for addr, expected in zip(report["matches"], ["a", "b"], strict=True):
            view = cloud("save", revision=rev, path=addr["path"], line=addr["line"])
            self.assertEqual(addr, view["function"])
            self.assertEqual([], view["incoming"])
            self.assertEqual(expected, view["outgoing"][0]["site"]["name"])
        key = report["matches"][0]["key"]
        with self.assertRaises(ValueError):
            cloud("save", key=key)
        other.write_text("def bad(:")
        with patch("project.inspect_language", side_effect=AssertionError):
            self.assertEqual({"status": "stale"}, cloud("save", revision=rev, key=key))
        new = cloud("save")
        self.assertNotEqual(key, new["function"]["key"])
        self.assertEqual("unknown", cloud("save", revision=new["revision"], key=key)["status"])
        self.assertEqual([], new["incoming"])
        self.assertEqual("incomplete", cloud("caller")["outgoing"][0]["resolution"])
        self.assertEqual(["C.py"], [r["path"] for r in new["incomplete"]])

    def test_cloud_kotlin_object_calls_are_not_instance_calls(self):
        self.kt.write_text("""object Book {
    fun save() = store()
    fun local() = save()
    fun explicit() = this.save()
}
class Photo { fun save() = compress() }
""")
        (self.root / "C.kt").write_text("""fun cross() = Book.save()
fun argument(Book: Photo) = Book.save()
fun localName() { val Book = Photo(); Book.save() }
fun instance() = Photo().save()
fun unresolved() = Photo.save()
fun callResult() = Book().save()
""")
        files = ["A.kt", "C.kt"]
        self.manifest.write_text(json.dumps(dict(self.config, languages=["kotlin"], files=files)))
        def origins(name):
            view = project.zoom(self.manifest, name, cloud=True)
            self.assertEqual("located", view["status"], view)
            return [e["origin"]["name"] for e in view["incoming"]]
        self.assertEqual(["Book.local", "Book.explicit", "cross"], origins("Book.save"))
        self.assertEqual(["localName", "instance"], origins("Photo.save"))
        # У ремонта прежний протокол. Наблюдение не расширяет допуск к изменению кода.
        source = {p: (self.root / p).read_bytes() for p in files}
        graph = project.inspect_language("kotlin", source, trace="--graph")
        self.assertEqual("save", graph["A.kt"]["functions"][0]["name"])
        self.assertEqual("dynamic", graph["C.kt"]["functions"][0]["sites"][0]["kind"])

    def test_lambda_layer_rechecks_outer_sites_and_keeps_its_own_slots(self):
        self.kt.write_text("""object Box {
    fun part() = 1
    fun run() {
        part()
        collect { Box.part(); collect { part() } }
        part()
    }
    fun nested() = collect { part -> part() }
}
""")
        self.py.write_text("""def part(): return 1
def run():
    part()
    collect(lambda: (part(), collect(lambda: part())))
    part()
def nested(): return collect(lambda part: part())
""")
        self.manifest.write_text(json.dumps(self.config))
        for lang in ("python", "kotlin"):
            with self.subTest(lang=lang):
                base = project.zoom(self.manifest, "part", language=lang, cloud=True)
                view = project.zoom(self.manifest, "part", language=lang, cloud=True, lambdas=True,
                                    key=base["function"]["key"], revision=base["revision"])
                nested = view.pop("lambdas")
                self.assertEqual(base, view)
                self.assertEqual("matched", nested["status"])
                self.assertEqual([1, 3], [edge["slot"] for edge in base["incoming"]])
                self.assertEqual([1, 3], [edge["slot"] for edge in nested["incoming"]])
                self.assertEqual([1, 2], [edge["site"]["depth"] for edge in nested["incoming"]])
                self.assertTrue(all(e["target"] == base["function"] for e in nested["incoming"]))
                source = nested["incoming"][0]["origin"]
                self.assertTrue(source["name"].endswith("run"))
                caller = project.zoom(self.manifest, source["name"], language=lang, cloud=True,
                                      lambdas=True, key=source["key"], revision=base["revision"])
                self.assertEqual(nested["incoming"][1], caller["lambdas"]["outgoing"][2])
                self.assertFalse(caller["executed"])

    def test_lambda_layer_mismatch_withholds_links_and_handles_overflow(self):
        self.manifest.write_text(json.dumps(dict(self.config, languages=["python"], files=["B.py"])))
        self.py.write_text("def f(): return (lambda: (" + "f()," * 80 + "), f())")
        view = project.zoom(self.manifest, "f", cloud=True, lambdas=True)
        self.assertEqual(1, len(view["outgoing"]))
        self.assertEqual("incomplete", view["lambdas"]["status"])
        self.assertEqual(64, len(view["lambdas"]["outgoing"]))
        raw = b"0\t1\n1\t0\tZg==\t-\t1:call:Zg==\t\t1:1:call:Zg==\n"
        rows = project.parse_results(raw, ["B.py"], trace="--layers")
        with patch("project.inspect_language", return_value=rows):
            view = project.zoom(self.manifest, "f", cloud=True, lambdas=True)
            self.assertEqual("mismatch", view["lambdas"]["status"])
            self.assertNotIn("incoming", view["lambdas"])
            self.assertEqual(1, len(view["incoming"]))
        with self.assertRaises(ValueError):
            project.zoom(self.manifest, "f", lambdas=True)
        with self.assertRaises(ValueError):
            project.parse_sites("0:1:dynamic", nested=True)

    def test_cloud_bounds_and_same_line_overloads(self):
        self.kt.write_text("fun f(x: Int) = x; fun f(x: String) = x\nfun test() = f(1)")
        self.manifest.write_text(json.dumps(dict(self.config, languages=["kotlin"], files=["A.kt"])))
        report = project.zoom(self.manifest, "f", cloud=True)
        left, right = report["matches"]
        self.assertEqual(left["line"], right["line"])
        self.assertNotEqual(left["key"], right["key"])
        view = project.zoom(self.manifest, "f", cloud=True, key=right["key"], revision=report["revision"])
        self.assertEqual(right, view["function"])
        self.assertEqual([], view["incoming"])
        self.py.write_text("def f(): f()\ndef g():\n" + "    f()\n" * 100)
        self.manifest.write_text(json.dumps(dict(self.config, languages=["python"], files=["B.py"])))
        report = project.zoom(self.manifest, "f", cloud=True)
        self.assertTrue(report["limited"])
        self.assertEqual(32, len(report["incoming"]))
        self.assertEqual(report["outgoing"][0], report["incoming"][0])
        self.assertEqual(64, len(project.zoom(self.manifest, "g", cloud=True)["outgoing"]))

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


def _delivery(window, delivery, stop):
    # Отдельный процесс. os._exit обрывает его без finally и без штатного
    # закрытия соединения. Тест никогда не исполняет входной код.
    if stop == "transaction":
        with window._transaction() as db:
            db.execute("INSERT INTO launches VALUES (1, ?, 'worker', NULL)", (delivery,))
            db.execute("UPDATE observation SET starts=1")
            os._exit(21)
    execution = window.enter(delivery, "worker")
    if execution is None:
        return
    if stop == "started":
        os._exit(22)
    window.finish(execution, 7)
    if stop == "recorded":
        os._exit(23)


class QueueRestartTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.job = queue_mirror.Job("project", "work", "v2")
        self.window = Window.create(Path(tmp.name) / "runs.sqlite3", self.job)

    def start(self, delivery="same", stop=None):
        proc = multiprocessing.get_context("spawn").Process(target=_delivery, args=(self.window, delivery, stop))
        proc.start()
        self.addCleanup(self.reap, proc)
        return proc

    @staticmethod
    def reap(proc):
        if proc.is_alive():
            proc.kill()
        proc.join(10)
        proc.close()

    def wait(self, proc, expected=0):
        proc.join(15)
        self.assertEqual(proc.exitcode, expected)

    def read(self, window=None):
        return queue_mirror.compare((window or self.window).snapshot(), expected=7, usual="worker",
                                    allowed=frozenset({"worker", "local"}))

    def test_interrupted_before_commit_can_enter_once(self):
        self.wait(self.start(stop="transaction"), 21)
        self.assertEqual(self.read().status, "pending")
        self.wait(self.start())
        self.window.close()
        self.assertEqual(self.read().status, "match")

    def test_interrupted_after_entry_never_relaunches_itself(self):
        self.wait(self.start(stop="started"), 22)
        first = self.window.snapshot().receipts
        self.assertEqual(len(first), 1)
        self.wait(self.start())
        self.window.close()
        self.assertEqual(self.window.snapshot().receipts, first)
        self.assertEqual(self.read().status, "unfinished")

    def test_restart_after_result_and_a_real_second_entry(self):
        self.wait(self.start(stop="recorded"), 23)
        first = self.window.snapshot().receipts
        self.wait(self.start())
        self.assertEqual(self.window.snapshot().receipts, first)
        self.wait(self.start("second"))
        self.window.close()
        receipts = self.window.snapshot().receipts
        self.assertEqual([r.result for r in receipts], [7, 7])
        self.assertNotEqual(receipts[0].execution, receipts[1].execution)
        self.assertEqual(self.read().status, "duplicate")

    def test_concurrent_replays(self):
        processes = [self.start() for _ in range(4)]
        for proc in processes:
            self.wait(proc)
        self.window.close()
        self.assertEqual(self.read().status, "match")
        self.assertEqual(self.read().launches, 1)
        with self.assertRaises(ValueError):
            self.window.enter("other", "local")

    def test_missing_is_only_reported_after_explicit_close(self):
        self.assertEqual(self.read().status, "pending")
        self.window.close()
        self.assertEqual(self.read().status, "missed")
        self.window.path.unlink()
        self.assertEqual(self.read().status, "unknown")
        self.assertFalse(self.window.path.exists())
        replacement = Window.create(self.window.path, self.job)
        replacement.close()
        self.assertEqual(self.read().status, "unknown")

    def test_result_cannot_migrate_between_windows_or_be_replaced(self):
        other = Window.create(self.window.path.with_name("second.db"), self.job)
        first = self.window.enter("one", "worker")
        second = other.enter("one", "local")
        self.assertNotEqual(first, second)
        with self.assertRaises(ValueError):
            other.finish(first, 7)
        with self.assertRaises(ValueError):
            other.enter("one", "worker")
        other.finish(second, 7)
        with self.assertRaises(ValueError):
            other.finish(second, 0)
        other.close()
        self.assertEqual(self.read(other).status, "alternative")
        self.assertEqual(self.read(Window(other.path, queue_mirror.Job("project", "work", "v1"),
                                          other.token)).status, "unknown")

    def test_loss_of_result_or_tail_is_not_a_missed_start(self):
        execution = self.window.enter("one", "worker")
        self.window.finish(execution, 7)
        self.window.close()
        for change in ("UPDATE launches SET result=NULL", "DELETE FROM launches"):
            with self.window._transaction() as db:
                db.execute(change)
            self.assertEqual(self.read().status, "unknown")
            self.assertIsNone(self.read().launches)


if __name__ == "__main__":
    unittest.main()


class ProbeLevelsTest(unittest.TestCase):
    def test_move_the_test_with_the_argument(self):
        import probe_levels as lab
        row = tuple(range(10))
        for source in lab.ROLES:
            for target in lab.ROLES:
                moved = lab.align(row, source, target)
                self.assertEqual(moved[0], row[0])
                for i in range(3):
                    self.assertEqual(moved[1+target[i]], row[1+source[i]])
                self.assertEqual(lab.align(moved, target, source), row)
        with self.assertRaises(ValueError):
            lab.align(row, (0, 0, 2), (0, 1, 2))

    def test_skip_a_redundant_second_probe(self):
        import probe_levels as lab
        past = [(1, 1, 0), (1, 1, 0), (0, 0, 1)]
        self.assertEqual(lab.schedule([0, 1, 2], past, 1), [0, 1, 2])
        self.assertEqual(lab.schedule([0, 1, 2], past, 3), [0, 2, 1])
        self.assertEqual(lab.schedule([2, 1, 0], [], 3), [2, 1, 0])

    def test_new_roles_and_no_difference(self):
        import probe_levels as lab
        known = (lab.integer_ops.DIV, lab.integer_ops.ADD, "L", (0, 1, 2))
        other = known[:3] + ((1, 0, 2),)
        tables = lab.train({(known, 3): (False, True, False, False)})
        self.assertEqual(lab.history(tables, other, 3)[0], 2)
        self.assertEqual(lab.history(tables, other, 4), (4, [(False, False, True, False)]))
        result = lab.measure(tables, {(other, 11): (False,) * 4})
        self.assertEqual(result["found"], 0)
        self.assertEqual(set(result["checks"].values()), {16})
        self.assertEqual(set(result["first_hits"].values()), {0})
        hit = lab.measure(tables, {(other, 11): (False, False, True, False)})
        self.assertEqual(hit["checks"]["aligned_1"], 4)
        self.assertEqual(hit["checks"]["original"], 10)

    def test_incomplete_execution_cannot_count_as_success(self):
        import probe_levels as lab
        form = (lab.integer_ops.DIV, lab.integer_ops.MOD, "R", (0, 1, 2))
        with patch("probe_levels.subprocess.run", return_value=subprocess.CompletedProcess([], 0, stdout="1\n")):
            with self.assertRaises(RuntimeError):
                lab.evaluate([form], [3])


class LevelChoiceTest(unittest.TestCase):
    def setUp(self):
        import level_choice as choice
        self.choice = choice
        self.form = (choice.lab.integer_ops.DIV, choice.lab.integer_ops.ADD, "L", (0, 1, 2))

    def test_strict_cost_and_ties(self):
        options = dict(a=(0, 1, 2), b=(2, 0, 1))
        decide = self.choice.decide
        self.assertEqual(decide(options, [], "b"), "b")
        self.assertEqual(decide(options, [(False, False, False)], "b"), "b")
        self.assertEqual(decide(options, [(False, False, True)], "a"), "b")
        self.assertEqual(decide(options, [(True, False, False)], "b"), "a")

    def test_no_control_leak_or_duplicate_input(self):
        data = {(self.form, 3): (True, False, False, False)}
        with self.assertRaises(ValueError):
            self.choice.Selector(data, data)
        with self.assertRaises(ValueError):
            self.choice.measure(data, {}, data, [(0, 1)])
        with self.assertRaises(ValueError):
            self.choice.measure({}, {}, data, [(1, 1)])
        without = self.choice.measure({}, {}, data, [(1, 0)])
        self.assertEqual(without["chosen"], {"original": 1})
        self.assertEqual(without["checks"]["revised"], 2)

    def test_no_repetition_after_switch(self):
        # Два прежних случая с успехом первой пробы не влияют
        # на выбор продолжения, когда она уже дала совпадение.
        calibration = {(self.form, n): row for n, row in enumerate([
            (True, True, False, False), (True, True, False, False), (False, False, True, False)])}
        selector = self.choice.Selector({}, calibration)
        options = {"language": (0, 1, 2, 3), "roles": (2, 0, 1, 3)}
        self.assertEqual(selector.after_miss(self.form, "language", options), ("roles", (0, 2, 1, 3)))
        self.assertEqual(options["language"], (0, 1, 2, 3))

    def test_unseen_roles_and_complete_negative(self):
        other = self.form[:3] + ((1, 0, 2),)
        previous = (False, True, False, False)
        result = self.choice.measure({(self.form, 3): previous}, {(self.form, 4): previous},
                                     {(other, 11): (False,) * 4}, [(0, 1, 2, 3)])
        self.assertEqual(result["chosen"], {"aligned": 1})
        self.assertEqual(result["counts"]["quiet"], 1)
        self.assertEqual(set(result["checks"].values()), {4})

    def test_cost_of_one_regression_and_cancelled_probe(self):
        options = dict(a=(0, 1, 2), b=(2, 0, 1))
        evidence = [(True, False, False), (False, False, True), (False, False, True)]
        self.assertEqual(self.choice.decide(options, evidence, "a"), "b")
        self.assertEqual(self.choice.protect(options, evidence, "a"), "a")
        self.assertEqual(self.choice.protect(options, evidence[1:], "a"), "b")
        previous = (True, False, False, False)
        selector = self.choice.Selector({(self.form, 3): previous}, {(self.form, 4): previous})
        order = (0, 1, 2, 3)
        current, _, _ = selector.choose(self.form, order)
        for removed in order:
            _, fixed, changed, _, guarded = selector.withdraw(self.form, order, removed, current)
            for plan in (fixed, changed, guarded):
                self.assertEqual(sorted(plan), sorted(set(order) - {removed}))
        with self.assertRaises(ValueError):
            selector.withdraw(self.form, order, 4, current)


class MissingProbeTest(unittest.TestCase):
    def setUp(self):
        import missing_probe as lab
        self.lab = lab
        self.form = (lab.lab.integer_ops.DIV, lab.lab.integer_ops.SUB, "L", (0, 1, 2))
        self.selector = lab.level_choice.Selector({}, {})

    def test_silence_recovery_and_confirmed_absence(self):
        def probe(observed, blocked):
            return self.lab.next_probe(self.selector, self.form, (0, 1), observed, blocked)
        self.assertEqual(probe({}, {0, 1}), ("incomplete", None))
        self.assertEqual(probe({0: False}, {1}), ("incomplete", None))
        self.assertEqual(probe({0: False}, set()), ("probe", 1))
        self.assertEqual(probe({0: False, 1: False}, set()), ("all_checked", None))
        self.assertEqual(probe({0: True}, {1}), ("different", None))

    def test_no_vote_from_a_missing_answer(self):
        for observed, blocked in (({0: None}, set()), ({0: 0}, set()), ({0: False}, {0}),
                                  ({2: False}, set()), ({}, {3})):
            with self.assertRaises(ValueError):
                self.lab.next_probe(self.selector, self.form, (0, 1), observed, blocked)

    def test_only_matching_past_guides_the_next_question(self):
        rows = [(True, True, False, False), (True, True, False, False), (False, False, True, False)]
        selector = self.lab.level_choice.Selector({}, {(self.form, i): row for i, row in enumerate(rows)})
        self.assertEqual(self.lab.next_probe(selector, self.form, (1, 2, 0, 3), {}, {0, 3}), ("probe", 1))
        self.assertEqual(self.lab.next_probe(selector, self.form, (1, 2, 0, 3), {0: False}, {3}), ("probe", 2))

    def test_difference_only_in_blocked_probe(self):
        data = {(self.form, 11): (False, False, False, True)}
        counts = self.lab.measure(self.selector, data, 4)
        self.assertEqual(counts["only_blocked"], 3)
        self.assertEqual(counts["silence_errors"], 9)
        self.assertEqual(counts["possible"], 6)


class ExpectedReceiptTest(unittest.TestCase):
    def setUp(self):
        import expected_receipt as lab
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        job = queue_mirror.Job("project", "probe", "v2")
        form = (lab.lab.integer_ops.ADD, lab.lab.integer_ops.SUB, "L", (0, 1, 2))
        self.loop = lab.ExpectedReceipts(job, lab.level_choice.Selector({}, {}), form, (0, 1))

    def reserve(self, index):
        window = Window.create(self.root / f"{index}.db", self.loop.address(index))
        self.loop.expect(index, window)
        return window

    def test_wait_then_resume_without_duplicate_launch(self):
        first = self.reserve(0)
        execution = first.enter("ticket", "compare")
        second = self.reserve(1)
        second.finish(second.enter("second", "compare"), 0)
        second.close()
        self.assertEqual(self.loop.plan().status, "wait")
        first.finish(execution, 0)
        self.assertEqual(self.loop.plan().pending, (0,))
        first.close()
        self.assertEqual(self.loop.plan().status, "all_checked")
        self.assertEqual(self.loop.plan(), self.loop.plan())
        self.assertEqual(len(first.snapshot().receipts), 1)
        with self.assertRaises(ValueError):
            self.loop.expect(0, first)

    def test_no_retry_after_missed_or_unreadable(self):
        first = self.reserve(0)
        self.assertEqual(self.loop.plan().next_index, 1)
        first.close()
        self.assertEqual(self.loop.plan().gaps, ((0, "missed"),))
        self.assertIsNone(self.loop.plan().next_index)
        first.path.unlink()
        self.assertEqual(self.loop.plan().gaps, ((0, "unknown"),))
        self.assertFalse(first.path.exists())
        self.assertIsNone(self.loop.plan().next_index)

    def test_wrong_job_or_an_existing_launch(self):
        wrong = Window.create(self.root / "other.db", queue_mirror.Job("project", "probe/probe/0", "v1"))
        with self.assertRaises(ValueError):
            self.loop.expect(0, wrong)
        already = Window.create(self.root / "started.db", self.loop.address(0))
        already.enter("ticket", "compare")
        with self.assertRaises(ValueError):
            self.loop.expect(0, already)
        self.assertEqual(self.loop.plan().next_index, 0)

    def test_unfinished_is_not_disagreement(self):
        window = self.reserve(0)
        window.enter("ticket", "compare")
        window.close()
        self.assertEqual(self.loop.plan().gaps, ((0, "unfinished"),))

    def test_reject_out_of_protocol_result(self):
        window = self.reserve(0)
        window.finish(window.enter("ticket", "compare"), 2)
        window.close()
        self.assertEqual(self.loop.plan().gaps, ((0, "invalid_result"),))

    def test_late_difference_withdraws_previously_suggested_probe(self):
        window = self.reserve(0)
        self.assertEqual(self.loop.plan().next_index, 1)
        window.finish(window.enter("ticket", "compare"), 1)
        window.close()
        self.assertEqual(self.loop.plan().status, "different")
        with self.assertRaises(ValueError):
            self.reserve(1)

    def test_wait_is_a_prediction_not_a_verdict(self):
        import expected_receipt as lab
        form = self.loop.form
        row = (True, False, False, False)
        selector = lab.level_choice.Selector({(form, 3): row}, {(form, 4): row})
        self.loop = lab.ExpectedReceipts(self.loop.job, selector, form, (0, 1))
        first = self.reserve(0)
        self.assertEqual(self.loop.plan(conserve=True).status, "wait")
        self.assertEqual(self.loop.plan().next_index, 1)
        first.finish(first.enter("ticket", "compare"), 0)
        self.assertEqual(self.loop.plan(conserve=True).status, "wait")
        first.close()
        self.assertEqual(self.loop.plan(conserve=True).next_index, 1)

    def test_wait_price_and_tie(self):
        from wait_value import Price
        price = Price(5, 2, 3, 1)
        self.assertEqual(price.losses(True, True), (3, 3))
        self.assertEqual(price.losses(False, True), (0, 5))
        self.assertEqual(price.losses(True, False), (3, 0))
        self.assertEqual(price.losses(False, False), (0, 0))
        self.assertEqual(Price(1, 2, 3, 1).losses(True, True), (3, 0))
        self.assertFalse(price.estimate([(True, True)], 0, 1).wait)
        for bad in ((-1, 1, 1, 1), (1, 0, 1, 1), (True, 1, 1, 1), (1, 1, -1, 1)):
            with self.assertRaises(ValueError):
                Price(*bad)

    def test_fork_does_not_invent_receipt_or_reserve(self):
        from wait_value import Price
        price = Price(2, 3, 1, 1)
        self.assertIsNone(self.loop.quote(price)[1])
        first = self.reserve(0)
        before = first.snapshot()
        plan, fork = self.loop.quote(price)
        self.assertIsNone(fork.estimate)
        self.assertEqual(plan, self.loop.plan())
        self.assertEqual(first.snapshot(), before)
        self.assertEqual(list(self.loop.windows), [0])
        first.close()
        plan, fork = self.loop.quote(price)
        self.assertIsNone(fork)
        self.assertEqual(plan.status, "inspect_delivery")

    def test_branch_predicts_replan_and_reservation_rechecks_price(self):
        import expected_receipt as lab
        from wait_value import Price
        form = self.loop.form
        rows = [(True, True, False, False)] * 2 + [(False, False, True, False)]
        selector = lab.level_choice.Selector({(form, 3): rows[0]},
                                              {(form, 4+i): row for i, row in enumerate(rows)})
        self.loop = lab.ExpectedReceipts(self.loop.job, selector, form, (0, 1, 2))
        first = self.reserve(0)
        price = Price(1, 2, 1, 1)
        plan, fork = self.loop.quote(price)
        self.assertEqual((fork.parallel, fork.after_match, fork.after_difference), (1, 2, "different"))
        self.assertEqual(plan.status, "wait")
        self.assertEqual(self.loop.plan(price=Price(5, 2, 1, 1)).next_index, 1)
        other = Window.create(self.root / "other.db", self.loop.address(1))
        with self.assertRaises(ValueError):
            self.loop.expect(1, other, price=price)
        first.finish(first.enter("first", "compare"), 0)
        self.assertEqual(self.loop.quote(price), (plan, fork))
        first.close()
        self.assertEqual(self.loop.plan(price=price).next_index, fork.after_match)
        with self.assertRaises(ValueError):
            self.loop.expect(1, other, price=price)

    def test_no_second_test_after_difference_or_two_pending(self):
        import expected_receipt as lab
        from wait_value import Price
        price = Price(5, 2, 1, 1)
        self.loop = lab.ExpectedReceipts(self.loop.job, self.loop.selector, self.loop.form, range(3))
        first = self.reserve(0)
        _, fork = self.loop.quote(price)
        self.reserve(1)
        self.assertIsNone(self.loop.quote(price)[1])
        first.finish(first.enter("first", "compare"), 1)
        first.close()
        self.assertEqual(self.loop.plan(price=price).status, fork.after_difference)
        self.assertIsNone(self.loop.quote(price)[1])

    def test_policy_training_rejects_reuse(self):
        from wait_value import choose_policies
        rows = {(self.loop.form, 3): (True, False, False, False)}
        with self.assertRaises(ValueError):
            choose_policies(rows, rows, {}, 4)


class FixtureTimingTest(unittest.TestCase):
    def test_exact_outputs_required_even_when_failure_counts_match(self):
        import fixture_timing as timing
        # Два отличающихся ответа могут одинаково не попасть в ожидания.
        with patch("fixture_timing.subprocess.run", return_value=subprocess.CompletedProcess([], 0, "4\n")):
            with self.assertRaisesRegex(RuntimeError, "Разные результаты"):
                timing.kotlin([(len, [1], 7)], [5])

    def test_incomplete_measurement_is_not_zero_cost(self):
        import fixture_timing as timing
        for output in ("5\n", "5\n1 10 5\n", "5\n1 0 5\n"):
            with patch("fixture_timing.subprocess.run", return_value=subprocess.CompletedProcess([], 0, output)):
                with self.assertRaises(RuntimeError):
                    timing.kotlin([(len, [1], 5)], [5])

    def test_fixed_probe_input_limits(self):
        import fixture_timing as timing
        for value in (True, 2**31, -(2**31)-1, "1\n2"):
            with self.assertRaises(ValueError):
                list(timing.encode([(len, [value], 0)]))
        with self.assertRaises(ValueError):
            list(timing.encode([(len, [1], "a\tb")]))

    def test_measurement_groups_have_separate_medians(self):
        import fixture_timing as timing
        output = "true\n" + "".join(f"{size} {v} 8\n" for size in (1, 16, 256, 4096) for v in range(1, 12))
        with patch("fixture_timing.subprocess.run", return_value=subprocess.CompletedProcess([], 0, output)):
            report = timing.kotlin([(len, [1], True)], [True])
        self.assertEqual(report[1], dict(serial_ns=6, parallel_ns=8, parallel_wins=3))


class SolutionProgressTest(unittest.TestCase):
    def test_same_failed_requirement_can_precede_verified_solution(self):
        from solution_progress import trial
        status, progress = trial([2, 4, 8, 16], set(range(4)), True)
        self.assertEqual(status, "verified")
        self.assertGreaterEqual(progress.failures, 4)
        self.assertEqual(progress.first_match, progress.failures + 1)
        self.assertGreater(len(progress.seen), progress.first_match)

    def test_repeated_observation_is_not_new_work(self):
        from solution_progress import Progress
        progress = Progress()
        for _ in range(2):
            progress.observe(frozenset({1}), 10, True)
        self.assertEqual((progress.failures, progress.replays), (1, 1))
        progress.observe(frozenset({2}), 10, True)
        self.assertEqual((progress.failures, len(progress.values)), (2, 1))
        with self.assertRaises(ValueError):
            progress.observe(frozenset({1}), 11, True)

    def test_undo_probe_does_not_add_to_initial_failure_streak(self):
        from solution_progress import Progress
        progress = Progress()
        progress.observe(frozenset({1, 2}), 10, False)
        progress.observe(frozenset({2}), 9, True)
        self.assertEqual((progress.failures, progress.first_match), (0, 1))

    def test_probe_observer_cannot_change_search_or_see_control(self):
        import compare_chains as chains
        args = chains.fixture(2, True), [2, 3], 5
        observed = []
        rejected = []
        good = chains.play(*args, [([5, 0], 5)], True, True, on_probe=lambda *x: observed.append(x))
        bad = chains.play(*args, [([5, 0], -5)], True, True, on_probe=lambda *x: rejected.append(x))
        self.assertEqual(good, chains.play(*args, [([5, 0], 5)], True, True))
        self.assertEqual((good[0], bad[0]), ("verified", "veto"))
        self.assertEqual(observed, rejected)

    def test_hint_changes_order_only_on_a_matching_case(self):
        from next_order import Hint, propose, level_choice
        selector = level_choice.Selector({}, {})
        form = ("+", "-", "L", (0, 1, 2))
        order = (0, 1, 2)
        hint = Hint(form, 0)
        self.assertEqual(propose(selector, form, order, hint), (0, 1))
        self.assertEqual(propose(selector, form, order, None), (0, 0))
        self.assertEqual(propose(selector, form, (0,), hint), (0, 0))
        self.assertEqual(propose(selector, form, (1, 2), hint), (1, 1))
        self.assertEqual(propose(selector, form[:3] + ((1, 0, 2),), order, hint), (0, 0))
        with self.assertRaises(ValueError):
            Hint(form, True)


class TransitionWindowTest(unittest.TestCase):
    def test_known_boundary_with_unknown_inner_order(self):
        import transition_window as w
        view = w.choices(w.Spec((1, 1, 3), (5, None, None, 8)), {})
        self.assertEqual(view.balances[2], 1 << 5)
        self.assertEqual(view.both, ({w.ADD, w.SUB}, {w.ADD, w.SUB}, {w.ADD}))

    def test_only_the_two_passes_together_determine_middle_operation(self):
        import transition_window as w
        view = w.choices(w.Spec((1, 1, 2, 2), (5, None, None, None, 9)), {})
        self.assertEqual(view.both[2], {w.ADD})
        self.assertEqual(view.forward[2], {w.ADD, w.SUB})
        self.assertEqual(view.backward[2], {w.ADD, w.SUB})

    def test_compare_every_sign_and_intermediate_value_with_full_search(self):
        from itertools import product
        import transition_window as w
        rng = Random(772)
        for size in range(1, 8):
            for _ in range(12):
                amounts, balances, signs = w.example(rng, size)
                public = tuple(x if i in (0, size) or rng.randrange(3) == 0 else None
                               for i, x in enumerate(balances))
                known = {i: sign for i, sign in enumerate(signs) if rng.randrange(4) == 0}
                view = w.choices(w.Spec(amounts, public), known)
                values = [0] * (size + 1)
                ops = [set() for _ in amounts]
                for path in product((w.ADD, w.SUB), repeat=size):
                    if any(path[i] != sign for i, sign in known.items()):
                        continue
                    trace = [public[0]]
                    for op, value in zip(path, amounts):
                        trace.append(trace[-1] + (value if op == w.ADD else -value))
                    if any(not 0 <= v <= 31 or goal not in (v, None) for v, goal in zip(trace, public)):
                        continue
                    for i, x in enumerate(trace):
                        values[i] |= 1 << x
                    for i, op in enumerate(path):
                        ops[i].add(op)
                self.assertEqual(view.both, tuple(ops))
                self.assertEqual(view.balances, tuple(values))
                for i, options in enumerate(ops):
                    self.assertLessEqual(options, view.forward[i] & view.backward[i])

    def test_withdrawing_receipt_cancels_the_proposal(self):
        import transition_window as w
        spec = w.Spec((1, 1), (2, None, 2))
        options = w.choices(spec, {0: w.ADD}).both
        draft = w.prepare(options, [1], {})
        self.assertEqual(draft, {1: w.SUB})
        self.assertEqual(w.prepare(w.choices(spec, {}).both, [1, 0], draft), {})
        self.assertEqual(w.prepare(w.choices(spec, {0: w.SUB}).both, [1], draft), {1: w.ADD})

    def test_missing_and_contradictory_evidence(self):
        import transition_window as w
        spec = w.Spec((2, 2), (0, None, 0))
        self.assertEqual(w.choices(spec, {}).both, ({w.ADD}, {w.SUB}))
        with self.assertRaises(ValueError):
            w.choices(spec, {1: w.ADD})
        with self.assertRaises(ValueError):
            w.choices(spec, {0: None})
        with self.assertRaises(ValueError):
            w.trial(spec, [0, 0], lambda i: w.ADD, 0)
        with self.assertRaises(ValueError):
            w.trial(spec, [0, 1], lambda i: w.SUB, 0)

    def test_one_slot_and_width_are_independent(self):
        import transition_window as w
        options = ({w.ADD, w.SUB}, {w.ADD}, {w.SUB})
        self.assertEqual(w.prepare(options, [0, 1, 2], {}, width=1), {})
        draft = w.prepare(options, [0, 1, 2], {})
        self.assertEqual(draft, {1: w.ADD})
        self.assertEqual(w.prepare(options, [1, 2], draft, capacity=1), draft)
        self.assertEqual(w.prepare(options, [1, 2], draft), {1: w.ADD, 2: w.SUB})

    def test_receipts_once_and_in_declared_order_even_when_known(self):
        import transition_window as w
        spec = w.Spec((1,) * 8, (0,) + (None,) * 7 + (8,))
        calls = []
        order = list(reversed(range(8)))

        def receive(i):
            calls.append(i)
            return w.ADD

        report = w.trial(spec, order, receive, 2)
        self.assertEqual(calls, order)
        self.assertEqual(report["all_auto"], 8)
        self.assertEqual(report["rare_auto"], 2)
        self.assertEqual(report["rare_width_1"], 2)
        self.assertEqual(report["wait"], 0)

    def test_ledger_open_example_in_both_directions(self):
        import transition_window as w
        path = Path(__file__).parent / "ledger/tests.json"
        _, (opening, changes), goal = json.loads(path.read_text(encoding="utf-8"))[0]
        spec = w.Spec(tuple(map(abs, changes)), (opening, None, None, goal), maximum=255)
        self.assertEqual(w.choices(spec, {}).both, ({w.ADD}, {w.SUB}, {w.ADD}))


class DependencySectionsTest(unittest.TestCase):
    def test_components_of_existing_projects(self):
        import dependency_sections as ds
        results = ds.fixtures()
        expected = {
            "shipping": [{"free_delivery", "Shipping.eligible", "Shipping.meets"}, {"bonus", "Bonus.eligible"}],
            "expenses": [{"label"}, {"payable", "subtotal", "qualifies"}],
            "ledger": [{"balance", "Account.apply", "Account.current"}],
        }
        for key, result in results.items():
            name, language = key.split("/")
            groups = [{f for f in group if not f.endswith(".__init__")} for group in result["groups"]]
            self.assertCountEqual(groups, expected[name])
            self.assertEqual((result["cuts"], result["uncertain"]), ([], []))
            if language == "python" and name == "shipping":
                self.assertIn("Shipping.__init__", next(g for g in result["groups"] if "free_delivery" in g))

    def test_ast_and_psi_keep_the_same_edges(self):
        import dependency_sections as ds
        graph, _ = ds.profile(Random(53), "mixed")
        expected = {f"f{node}": {f"f{v}" for v in calls} for node, calls in graph.items()}
        for language in ("python", "kotlin"):
            self.assertEqual(ds.analyze(language, ds.source(graph, language)), expected)

    def test_bridge_search_against_removing_each_edge(self):
        from itertools import combinations
        import dependency_sections as ds
        pairs = list(combinations(range(5), 2))
        for mask in range(1 << len(pairs)):
            graph = {i: set() for i in range(5)}
            for i, (a, b) in enumerate(pairs):
                if mask & (1 << i):
                    graph[a].add(b)
                    graph[b].add(a)
            expected = set()
            for a, b in pairs:
                if b not in graph[a]:
                    continue
                reachable = {a}
                for _ in graph:
                    reachable |= {v for u in reachable for v in graph[u] if {u, v} != {a, b}}
                if b not in reachable:
                    expected.add(frozenset((a, b)))
            self.assertEqual(ds.bridges(graph), expected)

    def test_no_guess_on_path_or_leaf_and_no_dependency_on_order(self):
        import dependency_sections as ds
        chain = {0: set(), **{i: {i - 1} for i in range(1, 2000)}}
        self.assertFalse(ds.detect(chain).cuts)
        graph, truth = ds.profile(Random(18), "clean")
        self.assertEqual(ds.pipeline(graph), (truth, set()))
        graph[1000] = {0}
        renamed = {f"x{1000 - i}": {f"x{1000 - j}" for j in graph[i]} for i in reversed(graph)}
        expected = {(f"x{1000 - i}", f"x{1001 - i}") for i in truth}
        self.assertEqual(ds.detect(renamed).cuts, expected)

    def test_wrapper_is_an_interval_and_extra_link_removes_it(self):
        import dependency_sections as ds
        graph = {0: set(), 1: {0}, 2: {1, 0}, 3: {2}, 4: {3}, 5: {4}, 6: {4, 5}}
        self.assertEqual(ds.pipeline(graph), (set(), {3, 4}))
        graph[6].add(1)
        self.assertEqual(ds.pipeline(graph), (set(), set()))

    def test_shared_dependency_is_not_an_exclusive_handoff(self):
        import dependency_sections as ds
        graph = {0: set(), 1: {0}, 2: {1, 0}, 3: {2}, 4: {3}, 5: {4, 3},
                 6: {2}, 7: {6}, 8: {7, 6}}
        found = ds.detect(graph)
        self.assertFalse(found.cuts)
        self.assertEqual(found.uncertain, {(3, 2), (6, 2)})

    def test_bad_graph_never_becomes_a_boundary(self):
        import dependency_sections as ds
        for graph in ({1: {2}}, {1: {2}, 2: {3}, 3: {1}}, {0: {0}}):
            with self.assertRaises(ValueError):
                ds.detect(graph)
        with self.assertRaises(ValueError):
            ds.analyze("python", {"a.py": b"def f(x): return missing(x)"})

    def test_intervals_do_not_confirm_each_other(self):
        import dependency_sections as ds
        a, b = ({3, 7}, {4, 5}), ({3, 4}, {5, 6})
        self.assertEqual(ds.agree(a, b), ({3}, {4}))
        self.assertEqual(ds.agree(a, a), (a[0], set()))

    def test_interval_with_two_points_does_not_break_the_tie(self):
        import dependency_sections as ds
        a, b = ({2, 4, 8}, set()), (set(), {2, 3, 4, 7, 8})
        self.assertEqual(ds.agree(a, b), (set(), {8}))
        self.assertEqual(ds.agree(a, b), ds.agree(b, a))


class SectionReviewTest(unittest.TestCase):
    def setUp(self):
        import section_review as r
        self.r = r
        chain = {0: set(), **{i: {i - 1} for i in range(1, 7)}}
        pair = {**chain, 2: {0, 1}, 5: {3, 4}}
        self.a = r.read(pair, "case", "A", 1, "whole")
        self.b = r.read({**pair, 6: {3, 5}}, "case", "B", 1, "whole")
        self.c = r.read({**pair, 5: {0, 1, 3, 4}}, "case", "C", 1, "whole")
        self.silent = r.read(chain, "case", "C", 1, "whole")
        self.key = r.hearing(self.a, self.b)[1][0].pattern
        self.rules = {self.key: (1, {"many"})}

    def test_challenge_and_return_to_original_when_evidence_disappears(self):
        from dataclasses import replace
        r = self.r
        self.assertEqual(r.review(self.a, self.b, self.rules, self.c), (set(), (3,)))
        for invalid in (None, self.a, self.b, replace(self.c, task="other"),
                        replace(self.c, revision=2), replace(self.c, level="local")):
            self.assertEqual(r.review(self.a, self.b, self.rules, invalid), ({3}, ()))
        self.assertEqual(r.review(self.a, self.b, self.rules, self.silent), ({3}, (3,)))
        self.assertEqual(r.review(self.a, self.b, self.rules, self.c, blocked={3}), ({3}, ()))
        self.assertEqual(r.review(self.a, self.b, self.rules, self.c, budget=0), ({3}, ()))
        with self.assertRaises(ValueError):
            r.hearing(self.a, self.a)

    def test_recover_only_with_a_separate_observation(self):
        from dataclasses import replace
        r = self.r
        a, b = self.a, self.c
        original, questions = r.hearing(a, b)
        self.assertFalse(original)
        rules = {questions[0].pattern: (1, {"point"})}
        self.assertEqual(r.review(a, b, rules, self.a), (set(), ()))
        self.assertEqual(r.review(a, b, rules, replace(self.a, origin="alias")), (set(), ()))
        self.assertEqual(r.review(a, b, rules, self.b), ({3}, (3,)))
        self.assertEqual(r.review(a, b, rules, replace(self.b, origin="C")), (set(), ()))

    def test_cost_of_retracting_can_be_protected_too(self):
        r = self.r
        case = self.a, self.b, self.c
        self.assertEqual(r.train([(case, set())] * (r.MIN_CASES - 1)), {})
        self.assertEqual(r.train([((self.a, self.b, self.a), set())] * 30), {})
        rows = [(case, set())] * 19 + [(case, {3})]
        self.assertIn(self.key, r.train(rows, 19))
        self.assertNotIn(self.key, r.train(rows, 19, symmetric=True))
        self.assertIn(self.key, r.train(rows + [(case, set())], 19, symmetric=True))

    def test_blocked_question_releases_a_place_without_becoming_a_vote(self):
        r = self.r
        qs = [r.Question(i, i >= 3, (i,)) for i in range(6)]
        rules = {q.pattern: (10 - q.pos, {"point"}) for q in qs}
        self.assertEqual(r.plan(qs, rules, 3, {3}, "reserve"), [qs[4], qs[5], qs[0]])
        self.assertEqual(r.plan(qs, rules, 3, {3, 4, 5}, "reserve"), qs[:3])
        self.assertEqual(r.plan(qs, rules, 1, set(), "ranked"), qs[:1])

    def test_shared_rule_uses_the_same_answer_and_smaller_gain(self):
        shared = self.r.shared_rules({1: (1, {"point", "band"}), 2: (2, {"band"})},
                                     {1: (2, {"point"}), 2: (4, {"point"})})
        self.assertEqual(shared, {1: (1, {"point"})})

    def test_modules_cover_every_position_once_with_one_budget(self):
        from dataclasses import replace
        r = self.r
        for whole, _, local, _ in r.examples("mixed", 200, 8, True):
            rules = {q.pattern: (1, {"point", "band"} if not q.proposed else {"many"})
                     for pair in (whole, local) for q in r.hearing(*pair[:2])[1]}
            tree = r.layout(whole, local, rules)
            self.assertLessEqual(len(tree.outer_questions) + len(tree.inner_questions), r.BUDGET)
            spans = [span for module in tree.modules for span in module]
            self.assertEqual([x for a, b in spans for x in range(a, b)], list(range(len(whole[0].marks))))
            outer, _ = r.review(*whole[:2], rules, whole[2])
            self.assertEqual({group[0][0] for group in tree.modules[1:]}, outer)
            with self.assertRaises(ValueError):
                r.layout(whole, (replace(local[0], task="different"), *local[1:]), rules)

    def test_original_flat_series_reproduced_without_review(self):
        for mode, seed, counts in (("mixed", 50137, (751, 34)), ("irregular", 9041, (300, 25))):
            report = self.r.compare(self.r.examples(mode, seed, 128), {}, {}, {})
            self.assertEqual((report["base"]["right"], report["base"]["wrong"]), counts)
            self.assertEqual(report["base"], report["protected"])


class SectionScaleTest(unittest.TestCase):
    def setUp(self):
        import section_scale as s
        self.s = s
        self.whole, _, self.local, self.truth = next(s.review.examples("irregular", 509, 1, True))

    def samples(self, errors, count=32, task="training"):
        s = self.s
        costs = {width: errors.get(width, (50, 50)) for width in s.WIDTHS}
        return [s.Sample(task + str(i), (2,) * 9, costs) for i in range(count)]

    def test_strict_gain_and_no_self_calibration(self):
        s = self.s
        best = self.samples({12: (5, 0), 15: (0, 0)})
        self.assertEqual(s.choose(best, "other", (2,) * 9), 15)
        self.assertEqual(s.choose(best, "training0", (2,) * 9), 12)
        self.assertEqual(s.choose(best, "other", ()), 12)
        tie = self.samples({12: (4, 0), 15: (0, 1)})
        self.assertEqual(s.choose(tie, "other", (2,) * 9), 12)
        trade = self.samples({12: (5, 0), 15: (0, 1)})
        self.assertEqual(s.choose(trade, "other", (2,) * 9), 15)
        self.assertEqual(s.choose(trade, "other", (2,) * 9, guard=True), 12)

    def test_scale_is_bound_to_both_boards_and_witness(self):
        s = self.s
        n = len(self.whole[0].links)
        a, b, c = self.local
        self.assertEqual(s.project(self.whole[0], (12,) * n), a)
        other = s.project(self.whole[2], (9,) * n)
        self.assertFalse(s.review.independent(a, b, other))
        with self.assertRaises(ValueError):
            s.review.hearing(a, other)
        for spans in ((9,), (0,) * n, (True,) * n):
            with self.assertRaises(ValueError):
                s.project(self.whole[0], spans)
        with self.assertRaises(ValueError):
            s.project(c, (12,) * n)

    def test_region_plan_uses_only_two_schemas_and_one_budget(self):
        s = self.s
        a, b, _ = self.whole
        samples = self.samples({12: (4, 0), 6: (0, 0)})
        spans = s.select(a, b, samples, regional=True)
        self.assertEqual(len(spans), len(a.links))
        self.assertEqual(spans, s.select(b, a, samples, regional=True))
        for start, end in s.regions(a, b):
            self.assertEqual(len(set(spans[start:end])), 1)
        local = tuple(s.project(view, spans) for view in self.whole)
        rules = {q.pattern: (1, {"many"}) for row in (self.whole, local)
                 for q in s.review.hearing(*row[:2])[1]}
        cuts, count = s.run(self.whole, spans, rules)
        self.assertLessEqual(count, s.review.BUDGET)
        outer, _ = s.review.review(a, b, rules, self.whole[2])
        self.assertLessEqual(outer, cuts)
        _, no_source = s.run((a, b, None), spans, rules)
        self.assertEqual(no_source, 0)

    def test_real_scale_change_per_region(self):
        s = self.s
        graph = {0: set(), **{i: {i - 1} for i in range(1, 12)}}
        graph[3].add(0)
        graph[11].add(4)
        a, b = [s.review.read(graph, "case", name, 1, "whole") for name in "AB"]
        samples = self.samples({12: (1, 0), 9: (0, 0)})
        samples += [s.Sample("long" + str(i), (7,) * 9, {w: (int(w != 15), 0) for w in s.WIDTHS})
                    for i in range(32)]
        self.assertEqual(s.select(a, b, samples, regional=True), (9,) * 4 + (15,) * 8)

    def test_diagnosis_is_exhaustive_and_not_an_extra_vote(self):
        s = self.s
        spans = (s.DEFAULT,) * len(self.whole[0].links)
        original = s.run(self.whole, spans, {})
        stats, details = s.diagnose(self.whole, {}, self.truth)
        self.assertEqual(stats["bands"], details["single"] + details["wider"])
        self.assertEqual(stats["missing"], len(self.truth - original[0]))
        self.assertEqual(sum(stats.values()), 2 * stats["missing"])
        self.assertEqual(original, s.run(self.whole, spans, {}))

    def test_reference_still_has_812_misses(self):
        r = self.s.review
        examples = r.examples("irregular", 9041 + 20000, 256, True)
        rules = r.train(((row[i], row[i + 1]) for row in examples for i in (0, 2)),
                        r.STRICT_COST, symmetric=True)
        summary = Counter()
        for whole, _, _, truth in r.examples("irregular", 9041 + 60000, 128, True):
            spans = (self.s.DEFAULT,) * len(whole[0].links)
            cuts, asked = self.s.run(whole, spans, rules)
            self.assertLessEqual(asked, r.BUDGET)
            summary.update(right=len(cuts & truth), wrong=len(cuts - truth), missed=len(truth - cuts))
        self.assertEqual(summary, dict(right=596, wrong=21, missed=812))

    def test_overlap_narrows_only_with_a_different_edge(self):
        windows = {}
        self.s.narrow(windows, {1, 2, 3, 5, 6})
        self.s.narrow(windows, {1, 2, 3})
        self.assertEqual(windows[3], (1, 4))
        self.s.narrow(windows, {3, 4, 5})
        self.assertEqual(windows[3], (3, 4))
        self.assertEqual(windows[4], (3, 6))
        self.assertEqual(windows[5], (5, 6))


class SlidingBoundaryTest(unittest.TestCase):
    def setUp(self):
        import sliding_boundary as sb
        self.sb = sb

    def test_extremes_owners_and_candidates_against_enumeration(self):
        from itertools import combinations, product
        sb = self.sb
        for expected in product(range(2), repeat=2):
            spec = sb.Contract(6, expected)
            for row in product((0, 1, None), repeat=5):
                seen = {i: x for i, x in enumerate(row, 1) if x is not None}
                paths = [path for path in combinations(range(1, 6), 2)
                         if all(seen.get(p, v) == v for p, v in zip(path, expected))]
                if not paths:
                    with self.assertRaises(ValueError):
                        spec.fit(seen)
                    continue
                log = sb.Journal(spec)
                for pos, value in seen.items():
                    log.accept(pos, value)
                for i, band in enumerate(log.bands):
                    possible = {path[i] for path in paths}
                    self.assertEqual((band.first, band.last), (min(possible), max(possible)))
                for op in range(1, 7):
                    owners = {1 + sum(p < op for p in path) for path in paths}
                    self.assertEqual(set(log.sections(op)), owners)
                self.assertIn(tuple(log.proposals(midpoint=True).values()), paths)
                if len(seen) == 5:
                    self.assertEqual(set(log.candidates()), {p for path in paths for p in path})

    def test_repeated_values_share_work_not_positions(self):
        sb = self.sb
        log = sb.Journal(sb.Contract(5, (7, 7)))
        self.assertEqual(list(log.sections(3)), [1, 2, 3])
        for pos, value in enumerate([0, 7, 7, 0], 1):
            log.accept(pos, value)
            log.accept(pos, value)
        self.assertEqual(log.reads, 4)
        self.assertEqual(log.proposals(), {0: 2, 1: 3})
        self.assertEqual(list(log.sections(3)), [2])
        log.withdraw(1)
        self.assertEqual(list(log.sections(3)), [2, 3])
        self.assertEqual(log.proposals(), {})

    def test_conflict_blocks_until_withdrawal(self):
        sb = self.sb
        log = sb.Journal(sb.Contract(3, (5,)))
        log.accept(1, 5)
        log.accept(2, 6)
        self.assertEqual(log.proposals(), {0: 1})
        with self.assertRaises(ValueError):
            log.accept(2, 5)
        self.assertFalse(log.proposals())
        self.assertFalse(log.sections(2))
        with self.assertRaises(ValueError):
            log.candidates()
        log.withdraw(2)
        log.accept(2, 5)
        self.assertEqual(log.bands, (sb.Band(1, 2),))
        log.withdraw(2)
        log.withdraw(1)
        log.accept(1, 6)
        with self.assertRaises(ValueError):
            log.accept(2, 6)
        self.assertFalse(log.proposals())
        log.withdraw(1)
        log.accept(1, 5)
        self.assertEqual(log.proposals(), {0: 1})

    def test_window_moves_and_never_charges_twice(self):
        sb = self.sb
        spec = sb.Contract(12, (2, 7))
        order = [6, 5, 7, 1, 2, 4, 10, 11, 3, 8, 9]
        for name in ("fixed", "blocks", "slide", "ready", "queue"):
            calls = []

            def read(i):
                self.assertNotIn(i, calls)
                calls.append(i)
                return i

            result = sb.run(spec, order, read, name, 2)
            self.assertEqual(result.final, {0: 2, 1: 7})
            self.assertEqual(result.reads, len(order))
            self.assertEqual(len(result.checked) + result.late, len(order))
            if name == "ready":
                self.assertEqual(result.late, 0)
                self.assertEqual(result.shared, len(order))
        self.assertEqual(sb.windows(12, {1}, 2, "slide", {})[0], [2, 3])
        self.assertEqual(sb.windows(12, {1}, 2, "blocks", {})[0], [2])
        self.assertEqual(sb.windows(12, {1, 2}, 2, "fixed", {})[0], [])

    def test_second_trace_only_reads_candidates(self):
        sb = self.sb
        log = sb.Journal(sb.Contract(7, (2, 3)))
        with self.assertRaises(ValueError):
            sb.refine(log, (1, 1), lambda _: 0)
        for pos, value in enumerate((3, 2, 2, 6, 3, 2), 1):
            log.accept(pos, value)
        self.assertEqual(log.candidates(), (2, 3, 5))
        other = {2: -1, 3: -2, 5: 1}
        self.assertEqual(sb.refine(log, (-1, 1), other.__getitem__), ({0: 2, 1: 5}, 3))
        # Согласованная ошибка второго примера может выбрать другое место.
        self.assertEqual(sb.refine(log, (-2, 1), other.__getitem__), ({0: 3, 1: 5}, 3))
        with self.assertRaises(ValueError):
            sb.refine(log, (0, 1), other.__getitem__)
        self.assertEqual(log.proposals(), {1: 5})

    def test_missing_and_invalid_records_are_not_negative_answers(self):
        sb = self.sb
        spec = sb.Contract(4, (4,))
        log = sb.Journal(spec)
        log.accept(1, 2)
        log.accept(3, 2)
        self.assertEqual(log.bands, (sb.Band(2, 2),))
        self.assertFalse(log.proposals())
        for pos, value in ((0, 4), (2, None), (True, 4)):
            with self.assertRaises(ValueError):
                log.accept(pos, value)
        for order in ([1, 2], [1, 1, 2]):
            with self.assertRaises(ValueError):
                sb.run(spec, order, lambda i: 4, "slide")
        with self.assertRaises(ValueError):
            sb.run(spec, [1, 2, 3], lambda i: 4, "slide", 0)


class BoundaryPickerTest(unittest.TestCase):
    def setUp(self):
        import boundary_picker as bp
        self.bp = bp

    def test_positions_need_complete_log_and_preserve_holes(self):
        bp = self.bp
        log = bp.Journal(bp.Contract(5, (1,)))
        log.accept(1, 1)
        with self.assertRaises(ValueError):
            log.candidate_groups()
        for pos, value in enumerate((2, 1, 0), 2):
            log.accept(pos, value)
        self.assertEqual(log.candidate_groups(), ((1, 3),))
        log.withdraw(2)
        with self.assertRaises(ValueError):
            log.candidate_groups()

    def test_update_matches_all_ordered_paths(self):
        from itertools import combinations, product
        groups = ((1, 2, 4), (2, 3, 5), (3, 4, 6))
        for row in product(range(2), repeat=6):
            forecast = dict(enumerate(row, 1))
            for expected in product(range(2), repeat=3):
                paths = [path for path in combinations(range(1, 7), 3)
                         if all(p in g and forecast[p] == x for p, g, x in zip(path, groups, expected))]
                if not paths:
                    with self.assertRaises(ValueError):
                        self.bp.update(groups, forecast, expected)
                else:
                    self.assertEqual(self.bp.update(groups, forecast, expected),
                                     tuple(tuple(sorted(set(col))) for col in zip(*paths)))

    def test_copies_do_not_inflate_availability(self):
        groups = ((1, 2), (3, 4), (5, 6))
        pool = {0: dict(enumerate((0, 0, 0, 1, 0, 1), 1)),
                1: dict(enumerate((0, 1, 0, 0, 0, 0), 1)),
                2: dict(enumerate((0, 0, 0, 1, 0, 0), 1)),
                3: dict(enumerate((0, 0, 0, 0, 0, 1), 1)),
                4: dict(enumerate((2, 3, 2, 2, 2, 2), 1))}
        self.assertEqual(self.bp.pick(groups, pool, "rare"), 1)
        self.assertEqual(self.bp.pick(groups, pool, "pairs"), 0)
        self.assertEqual(self.bp.pick(groups, pool, "close"), 0)

    def test_only_chosen_answers_open_and_neighbors_can_close(self):
        groups = ((1, 3), (2, 4))
        pool = {0: dict.fromkeys(range(1, 5), 1), 1: {1: 0, 2: 0, 3: 1, 4: 0},
                2: {1: 0, 2: 0, 3: 0, 4: 1}}
        calls = []

        def answer(key):
            calls.append(key)
            return (1, 0)

        self.assertEqual(self.bp.ask(groups, pool, "close", 0, answer), ([], "budget"))
        self.assertEqual(calls, [])
        self.assertEqual(self.bp.ask(groups, pool, "close", 2, answer),
                         ([(1, ((3,), (4,)))], "complete"))
        self.assertEqual(calls, [1])

    def test_no_guess_on_silence_or_conflict(self):
        groups = ((1, 2),)
        pool = {0: {1: 1, 2: 1}}
        self.assertEqual(self.bp.ask(groups, pool, "rare", 2, self.fail), ([], "indistinguishable"))
        self.assertEqual(self.bp.ask(((1,),), pool, "close", 1, self.fail), ([], "complete"))
        with self.assertRaises(ValueError):
            self.bp.ask(groups, {0: {1: 1}}, "rare", 1, self.fail)
        with self.assertRaises(ValueError):
            self.bp.ask(groups, pool, "rare", -1, self.fail)
        for value in ((), (3,), (None,), (True,)):
            with self.assertRaises(ValueError):
                self.bp.ask(groups, {0: {1: 1, 2: 2}}, "first", 1, lambda _: value)

    def test_replan_skips_spent_and_redundant_questions(self):
        groups = ((1, 2, 3),)
        pool = {0: {1: 0, 2: 1, 3: 1}, 1: {1: 1, 2: 2, 3: 2}, 2: {1: 0, 2: 1, 3: 0}}
        for policy in ("first", "rare", "close", "switch", "pairs"):
            calls = []

            def answer(key):
                calls.append(key)
                return (pool[key][2],)

            steps, reason = self.bp.ask(groups, pool, policy, 2, answer)
            self.assertEqual(calls, [0, 2])
            self.assertEqual((steps[-1][1], reason), (((2,),), "complete"))

    def test_shared_bad_label_can_pass_two_checks(self):
        stats = Counter()
        pool = {0: {1: 0, 2: 1}, 1: {1: 7, 2: 6}}
        self.bp.audit(stats, ((1, 2),), pool, (0, ((1,),)), lambda k: (pool[k][1],), [1])
        self.assertEqual(stats["disputed"], 1)
        self.assertEqual(stats["false_agreed"], 0)
        self.assertEqual(stats["shared_error_runs"], 1)


class GapMapTest(unittest.TestCase):
    def setUp(self):
        import gap_map
        self.gm = gap_map
        self.values = tuple(i % 2 for i in range(46))
        self.groups = tuple((4 * i + 1, 4 * i + 3) for i in range(11))
        self.pool = (self.values,) * 8

    def answers(self, row, indices):
        return tuple(row[self.groups[i][-1]] for i in indices)

    def test_slide_can_span_blocks_and_outer_can_span_windows(self):
        gm = self.gm
        for indices, policy in (((2, 3, 4), "slide"), (gm.OUTER, "map")):
            row = gm.target(self.values, [self.groups[i][-1] for i in indices])
            page = gm.choose(self.groups, [row], policy)
            self.assertEqual(page.indices, indices)
            self.assertLess(len(gm.choose(self.groups, [row], "blocks").indices), 3)
        self.assertEqual(page.level, "modules")
        self.assertEqual(len(gm.choose(self.groups, [row], "local_map").indices), 1)

    def test_multiple_changes_preserve_signs_and_do_not_cancel(self):
        gm = self.gm
        self.assertEqual(gm.target((0, 9, 0, 1, 0), (1, 2, 3, 4)), (0, 8, 0, 2, 0))
        choices, closed = gm.pivots(self.groups, "map")
        self.assertEqual(closed, 3)
        row = gm.target(self.values, choices)
        page = gm.choose(self.groups, [row], "map")
        self.assertEqual(page.indices, gm.OUTER)
        overlap = ((1, 5), (3, 7)) + tuple((i,) for i in range(8, 17))
        self.assertEqual(len(gm.pivots(overlap, "map")[0]), 1)

    def test_only_strict_improvement_gets_initiative(self):
        gm = self.gm
        for count in (1, 3):
            pivots = tuple(g[-1] for g in self.groups[:count])
            row = gm.target(self.values, pivots)
            result = gm.run(self.groups, self.values, (row,) * 8, "map", 1,
                            self.answers, finish="compete")
            self.assertEqual(result.extra, int(count == 1))
            self.assertEqual(len(gm.picker.points(result.groups)), 3)
            self.assertEqual(result.stop, "budget")

    def test_one_budget_and_no_repeated_reads_across_levels(self):
        gm = self.gm
        for limit in (0, 1, 4, 6, 11):
            seen = set()

            def read(row, indices):
                self.assertLessEqual(len(indices), 3)
                for i in indices:
                    self.assertNotIn((tuple(row), i), seen)
                    seen.add((tuple(row), i))
                return self.answers(row, indices)

            result = gm.run(self.groups, self.values, self.pool, "map", 8,
                            read, finish="batch", limit=limit)
            self.assertEqual(len(seen), limit)
            self.assertEqual(len(gm.picker.points(result.groups)), limit)
            self.assertEqual(result.stop, "complete" if limit == 11 else "budget")
        self.assertEqual({p.level for p, _ in result.steps}, {"modules", "sections"})

    def test_no_guess_and_no_new_budget_at_end(self):
        gm = self.gm
        result = gm.run(self.groups, self.values, self.pool, "map", 8, self.fail)
        self.assertEqual((result.groups, result.stop), (self.groups, "indistinguishable"))
        zero = gm.run(self.groups, self.values, self.pool, "map", 0, self.fail, finish="early")
        self.assertEqual((zero.steps, zero.extra), ((), 0))
        for bad in ((), (None,), (False,), (100,)):
            with self.assertRaises(ValueError):
                gm.run(self.groups, self.values, self.pool, "map", 1,
                       lambda *_: bad, finish="target")

    def test_partial_answer_reopens_no_eliminated_path(self):
        gm = self.gm
        groups = ((1, 3), (2, 4), (3, 5))
        narrowed = gm.accept(groups, tuple(range(6)), (1,), (2,))
        self.assertEqual(narrowed, ((1,), (2,), (3, 5)))
        with self.assertRaises(ValueError):
            gm.accept(narrowed, tuple(range(6)), (0,), (3,))
        with self.assertRaises(ValueError):
            gm.accept(groups, tuple(range(6)), (0, 2), (3, 3))

    def test_missing_copied_and_wrong_revision_witnesses_are_silent(self):
        from dataclasses import replace
        gm = self.gm
        whole, _, local, _, _, groups = next(gm.picker.cases(69041, 1))
        for witness in (None, whole[0], replace(whole[2], revision=2),
                        replace(whole[2], links=whole[0].links)):
            self.assertEqual(gm.opinion((*whole[:2], witness), local, {}, groups), ({}, 0))

    def test_one_hit_cannot_support_two_competing_owners(self):
        gm = self.gm
        whole, _, local, _, _, _ = next(gm.picker.cases(69041, 1))
        layout = gm.review.Layout((((0, 3), (3, 8), (8, 20)), ((20, 30),)), (1,), ())
        with patch.object(gm.review, "layout", return_value=layout):
            votes, count = gm.opinion(whole, local, {}, ((1, 3), (3, 6), (8, 20)))
            self.assertEqual((votes, count), ({2: 20}, 1))
            stats = Counter()
            gm.audit(stats, {0: 1, 1: 3, 2: 8}, votes, [1, 6, 20])
            self.assertEqual(stats, dict(right_silent=1, wrong_silent=1, wrong_dispute=1))

    def test_scattered_request_can_reach_both_ends(self):
        gm = self.gm
        groups = tuple(g if i in (0, 5, 10) else (g[-1],) for i, g in enumerate(self.groups))
        partial = gm.run(groups, self.values, self.pool, "map", 1, self.answers, finish="compete")
        self.assertEqual(partial.stop, "budget")
        result = gm.run(groups, self.values, self.pool, "scatter", 1, self.answers, finish="compete")
        self.assertEqual(result.stop, "complete")
        self.assertEqual(result.steps[0][0], gm.Page(8, "scattered", (0, 5, 10)))
        self.assertEqual(result.extra, 1)

    def test_every_prefix_matches_its_own_answers_and_keeps_truth(self):
        gm = self.gm
        for _, _, _, truth, values, groups in gm.picker.cases(1234, 3):
            pool = tuple(gm.picker.forecasts(values, Random(937), 8, True))
            for policy, mode in gm.VARIANTS.values():
                calls = []

                def read(row, indices):
                    self.assertLessEqual(len(indices), gm.WIDTH)
                    answers = tuple(row[truth[i]] for i in indices)
                    calls.append((row, indices, answers))
                    return answers

                out = gm.run(groups, values, pool, policy, 8, read, finish=mode, reserve=pool)
                self.assertEqual(len(out.steps), len(calls))
                self.assertLessEqual(len(calls), 8)
                before = groups
                for (page, after), (row, indices, answers) in zip(out.steps, calls):
                    self.assertEqual(indices, page.indices)
                    for i, (g, h) in enumerate(zip(before, after)):
                        self.assertIn(truth[i], h)
                        self.assertTrue(set(h) <= set(g))
                    for i, value in zip(indices, answers):
                        self.assertEqual({row[p] for p in after[i]}, {value})
                    self.assertNotEqual(before, after)
                    before = after

    def test_scattered_endgame_starts_only_when_remaining_gaps_fit(self):
        gm = self.gm
        for indices, level in (((0, 5, 10), "scattered"), ((0, 3, 7, 10), "sections")):
            groups = tuple(g if i in indices else (g[-1],) for i, g in enumerate(self.groups))
            result = gm.run(groups, self.values, self.pool, "map", 1, self.answers, finish="last")
            self.assertEqual(result.steps[0][0].level, level)
            self.assertEqual(len(result.steps), 1)


class CodeGapMapTest(unittest.TestCase):
    def setUp(self):
        import code_gap_map
        self.g = code_gap_map
        self.keys = (("+", ">"), ("+", "<"), ("-", ">"), ("-", "<"))
        self.table = {k: (k[0], 0, 0, k[1]) for k in self.keys}
        self.order = (0, 1, 2, 3)
        self.routes = ({0}, set(), set(), {1})

    def test_scattered_probes_ask_only_for_the_distinguishing_pair(self):
        for policy, batches in (("slide", ((0,), (3,))), ("last", ((0,), (3,))),
                                ("free", ((0, 3),)), ("rare", ((0, 3),))):
            for key, row in self.table.items():
                calls = []

                def read(indices):
                    calls.append(indices)
                    return tuple(row[i] for i in indices)

                result = self.g.identify(self.table, self.order, self.routes, policy, read)
                self.assertEqual(result.keys, (key,))
                self.assertEqual(result.batches, batches)
                self.assertEqual(tuple(calls), batches)

    def test_no_new_budget_for_extra_and_no_guess(self):
        result = self.g.identify(self.table, (0,), self.routes, "last",
                                 lambda _: ("+",), extra=(3,), budget=1)
        self.assertEqual(result.stop, "budget")
        self.assertEqual(result.keys, self.keys[:2])
        result = self.g.identify(self.table, (1, 2), self.routes, "last", self.fail)
        self.assertEqual((result.stop, result.keys), ("ambiguous", self.keys))
        stop = self.g.identify(self.table, self.order, self.routes, "queue", self.fail, budget=0)
        self.assertEqual(stop.stop, "budget")

    def test_can_request_one_new_input_after_stall(self):
        out = self.g.identify(self.table, (0, 1), self.routes, "last",
                              lambda ids: tuple(self.table[self.keys[0]][i] for i in ids), extra=(2, 3))
        self.assertEqual(out.keys, self.keys[:1])
        self.assertEqual(out.batches, ((0,), (3,)))
        with self.assertRaises(ValueError):
            self.g.identify(self.table, (0, 1), self.routes, "last", self.fail, extra=(1,))

    def test_typed_answers_and_missing_or_wrong_result(self):
        forecasts = {("a",): (False,), ("b",): (0,)}
        for value, keys in ((False, (("a",),)), (0, (("b",),)), (1, ())):
            result = self.g.identify(forecasts, (0,), ({0},), "last", lambda _: (value,))
            self.assertEqual(result.keys, keys)
        for missing in ((), (None,), (1, 2)):
            with self.assertRaises(ValueError):
                self.g.identify(forecasts, (0,), ({0},), "last", lambda _: missing)

    def test_same_partition_is_one_vote(self):
        rows = {k: (k[0], k[0], k[1]) for k in self.keys}
        profiles, counts, _ = self.g.split(self.keys, rows, (0, 1, 2))
        self.assertEqual(profiles[0], profiles[1])
        self.assertEqual(counts[self.keys[0], self.keys[2]], 1)

    def test_ownership_and_dependencies_are_not_inferred_from_matching_tokens(self):
        g = self.g
        a = g.lab.Snapshot(("X.f", "Y.f"), {"entry": {"X.f"}}, self.table)
        b = g.lab.Snapshot(("Y.f", "X.f"), a.routes, self.table)
        with self.assertRaises(ValueError):
            g.align(a, b, (("entry", ()),))
        g.verify_routes(self.table, self.routes)
        with self.assertRaises(ValueError):
            g.verify_routes(self.table, ({0}, set(), set(), {0}))

    def test_overflow_is_checked_before_the_last_step(self):
        self.assertFalse(self.g.portable("balance", (2**31 - 1, 1, -1)))
        self.assertFalse(self.g.portable("balance", (-2**31, -2**31)))
        self.assertFalse(self.g.portable("payable", (65536, 65536, 10)))
        self.assertTrue(self.g.portable("balance", (40, 9, -3, -6)))

    def test_untrusted_or_changed_source_never_runs(self):
        lab = self.g.lab
        with patch("subprocess.run") as launch:
            with self.assertRaises(ValueError):
                lab.check_source("ledger", "kotlin", {"Report.kt": b"fun balance() = 0"})
            with self.assertRaises(ValueError):
                lab.inputs("ledger", [["balance", [1, [False]], 0]])
            with self.assertRaises(ValueError):
                lab.inputs("expenses", [["other", [], 0]])
            launch.assert_not_called()

    def test_incomplete_or_nonportable_library_is_rejected_before_read(self):
        for bad in (None, 2**31, []):
            forecasts = {("a",): (0,), ("b",): (bad,)}
            with self.assertRaises(ValueError):
                self.g.identify(forecasts, (0,), ({0},), "last", self.fail)

    def test_lexical_window_does_not_count_strings_or_comments(self):
        tokens = self.g.lab.python_tokens(b'def f(a,b):\n    s = "a + b" # a > b\n    return a - b\n')
        self.assertEqual(list(tokens), ["NAME:-:NAME"])

    def test_controlled_style_variant_only_for_shipping(self):
        with patch("subprocess.run") as launch:
            with self.assertRaises(ValueError):
                self.g.lab.snapshot("ledger", "kotlin", [], implicit=True)
            launch.assert_not_called()

    def test_rare_pair_can_outweigh_larger_coverage(self):
        # Третий вход различает девять пар. Первый различает восемь,
        # но только он отличает четвёртую версию от шестой.
        rows = [(0, 0, 0)] * 3 + [(0, 1, 1), (1, 0, 1), (1, 1, 1)]
        forecasts = {(i,): row for i, row in enumerate(rows)}
        args = tuple(forecasts), forecasts, (0, 1, 2), ({0},) * 3
        self.assertEqual(self.g.choose(*args, "coverage", 1), (2,))
        self.assertEqual(self.g.choose(*args, "rare", 1), (0,))

    def test_decide_what_is_missing_without_spending_another_answer(self):
        g = self.g
        short = g.identify(self.table, self.order, self.routes, "coverage", lambda _: ("+",), budget=1)
        self.assertEqual(short.stop, "budget")
        self.assertEqual(g.next_step(short, self.table, self.order, ()), "open")
        self.assertEqual(g.next_step(short, self.table, (0, 1, 2), (3,)), "reserve")
        self.assertEqual(g.next_step(short, self.table, (0, 1, 2), ()), "unknown")
        self.assertEqual(g.next_step(g.Result((), (), "conflict"), self.table, (), ()), "conflict")
        self.assertEqual(short.batches, ((0,),))

    def test_best_case_is_per_version_and_excludes_reserve(self):
        table = {("a",): (0, 0), ("b",): (1, 0), ("c",): (1, 1)}
        self.assertEqual(self.g.best_remaining(table, 1), [{3: 3}, {1: 1, 2: 2}])
        self.assertEqual(self.g.best_remaining(table, 2), [{3: 3}, {1: 2, 2: 1}, {1: 3}])


class ToteGapTest(unittest.TestCase):
    def setUp(self):
        import tote_gap
        self.t = tote_gap
        self.table = {(x, y): (x, y, x, y) for x in range(2) for y in range(2)}
        self.inputs = self.table, (0,) * 4, ({0}, {1}, {0}, {1}), (("a", ()), ("b", ()))

    def test_trace_distinguishes_three_reasons_for_stopping(self):
        self.assertEqual(self.t.verify("FLEX", *self.inputs, (0,), 2, (0,))[1:], ("STALLED", False, 0))
        self.assertEqual(self.t.verify("ONCE", *self.inputs, (0,), 1, (0,))[1:], ("LIMIT", False, 0))
        self.assertEqual(self.t.verify("ONCE", *self.inputs, (0,), 2, (0, 3))[1:], ("UNIQUE", False, 1))
        self.assertEqual(self.t.verify("ONCE", *self.inputs, (0, 1), 2, (0, 1))[1:], ("UNIQUE", True, 0))

    def test_reject_early_curiosity_repeated_missing_and_excess_input(self):
        for trace in ((2, 1), (0, 3), (0, 0), (0,), (0, 1, 2)):
            with self.assertRaises(ValueError):
                self.t.verify("EXPLORE", *self.inputs, (0, 1), 2, trace)

    def test_no_removed_test_is_reintroduced(self):
        cases = list(self.t.orders(5))
        self.assertEqual(Counter(k for k, _, _ in cases), {"three": 5, "four": 5, "minus_one": 5, "minus_two": 10})
        for series, budget, order in cases:
            self.assertEqual(budget, 3 if series == "three" else 4)
            self.assertEqual(len(set(order)), {"minus_one": 4, "minus_two": 3}.get(series, 5))


class ConstructProbeTest(unittest.TestCase):
    def setUp(self):
        import construct_probe
        self.c = construct_probe
        self.sites = ("Bonus.eligible", "Shipping.meets")
        self.used = (("bonus", (100, 100)),)

    def test_equal_or_side_is_derived_from_survivors_and_current_inputs(self):
        for pair, kind in (((">", ">="), "equal"), (("<", ">"), "side")):
            left = [(">", op) for op in pair]
            q = self.c.construct(self.sites, left, self.used)
            self.assertEqual((q.fn, q.kind), ("free_delivery", kind))
            self.assertNotEqual(q.predict(left[0]), q.predict(left[1]))
            other = self.c.challenge(q)
            self.assertNotEqual(q.row, other.row)
            self.assertNotEqual(other.predict(left[0]), other.predict(left[1]))
            self.assertNotEqual(q, self.c.construct(self.sites, left, self.used + (q.row,)))

    def test_arithmetic_and_no_portable_probe(self):
        left = [("+",), ("-",), ("*",)]
        q = self.c.construct(("subtotal",), left, self.used)
        self.assertEqual(len({q.predict(k) for k in left}), 3)
        self.assertIsNone(self.c.construct(("subtotal",), left, (("subtotal", (2**31 - 1, 1)),)))
        self.assertIsNone(self.c.construct(("subtotal",), left[:1], self.used))

    def test_control_cannot_replace_the_original_trial_or_see_another_answer(self):
        import research_gap as research
        left = ((">",), (">=",))
        q = self.c.construct(("qualifies",), left, ())
        d = research.Decision(left[0], left, (q,), (False,), 1, "UNIQUE")
        for reply in (("stop", "UNKNOWN"), ("selected", "1")):
            with self.assertRaises(ValueError):
                research.review(lambda *args: reply, d, 0, self.fail)
        events = []

        def send(*args):
            events.append(args[0])
            return ("selected", "0") if args[0] == "court" else ("stop", "NO_CONTROL")

        self.assertEqual(research.review(send, d, 0, lambda row: events.append(row)), "NO_CONTROL")
        self.assertEqual(events, ["court", self.c.challenge(q).row, "-"])

    def test_gate_for_learning_and_shift(self):
        lessons = self.c.Lessons()
        a = self.c.Probe(0, "bonus", (9, 9))
        b = self.c.Probe(0, "bonus", (9, 8))
        for verdict, replay in (("VETO", None), ("VETO", True), ("NO_CONTROL", False), ("FIT", False)):
            lessons.observe("one", b, True, verdict, replay)
        self.assertEqual(lessons.freeze(), {})
        lessons.observe("one", b, True, "VETO", False)
        lessons.observe("one", a, True, "FIT", True)
        self.assertEqual(lessons.freeze(), {"side": 1})
        gate = self.c.Transfer(lessons.freeze())
        self.assertEqual(gate.choose((a, b)), 1)
        gate.observe(b, "FIT")
        self.assertEqual(gate.choose((a, b)), 0)
        self.assertEqual(lessons.freeze(), {"side": 1})


class SourceCheckTest(unittest.TestCase):
    def setUp(self):
        import source_check
        from dataclasses import replace
        self.s = source_check
        self.replace = replace
        self.graph = {"a": ("first",), "first": (), "copy": ("digest",), "digest": ("other", "first"),
                      "other": (), "b": ("independent",), "independent": ()}
        self.scope = self.s.Scope("project", "r1", ("qualifies", (20, 20)))
        self.initial = self.s.Trace(replace(self.scope, question=("qualifies", (10, 10))), "a", "initial")
        self.clean = self.s.Trace(self.scope, "b", "control")

    def test_partial_copy_and_new_address_do_not_count(self):
        copy = self.replace(self.clean, source="copy")
        self.assertIsNone(self.s.select(self.scope, [self.initial], [copy], self.graph))
        self.assertEqual(self.s.select(self.scope, [self.initial], [copy, self.clean], self.graph), self.clean)
        # Второй исходный источник имеет общий корень с кандидатом.
        extra = self.replace(self.initial, source="independent", packet="prior")
        self.assertIsNone(self.s.select(self.scope, [self.initial, extra], [self.clean], self.graph))

    def test_packet_binding_and_direct_trace(self):
        for bad in (self.replace(self.clean, direct=False), self.replace(self.clean, packet="initial"),
                    self.replace(self.clean, packet=" "), self.replace(self.clean, source="wrong"),
                    self.replace(self.clean, scope=self.replace(self.scope, project="project2")),
                    self.replace(self.clean, scope=self.replace(self.scope, revision="r2")),
                    self.replace(self.clean, scope=self.replace(self.scope, question=("bonus", (20, 20))))):
            self.assertIsNone(self.s.select(self.scope, [self.initial], [bad], self.graph))
        self.assertIsNone(self.s.select(self.scope, [], [self.clean], self.graph))
        self.assertIsNone(self.s.select(self.scope, [self.clean], [self.clean], self.graph))

    def test_unknowns_loops_and_incomplete_dependencies(self):
        for changes in ({"b": ("independent", "lost")}, {"first": ("a",)}, {"b": None},
                        {"b": ("cycle",), "cycle": ("b",)}, {"first": ("",)}):
            self.assertIsNone(self.s.select(self.scope, [self.initial], [self.clean], self.graph | changes))
        deep = {str(i): (str(i + 1),) for i in range(65)}
        self.assertIsNone(self.s.lineage(deep | {"65": ()}, "0"))
        diamond = {"top": ("a", "b"), "a": ("c",), "b": ("c",), "c": ()}
        self.assertEqual(self.s.lineage(diamond, "top"), set(diamond))

    def test_receipt_is_not_another_vote(self):
        r = self.s.Receipt(self.initial, False)
        self.assertEqual(self.s.audit(self.initial, r, False), "same")
        self.assertEqual(self.s.audit(self.initial, r, 0), "changed")
        self.assertEqual(self.s.audit(self.initial, r, None), "missing")
        self.assertEqual(self.s.audit(self.clean, r, False), "missing")
        self.assertEqual(self.s.audit(self.initial, None, False), "missing")

    def test_only_separate_replay_can_teach_the_ring(self):
        from construct_probe import Lessons, Probe
        book = Lessons()
        q = Probe(0, *self.initial.scope.question)
        reported = self.s.Receipt(self.initial, True)
        from construct_probe import challenge
        control_scope = self.replace(self.scope, question=challenge(q).row)
        control = self.s.Receipt(self.replace(self.clean, scope=control_scope), False)
        graph = self.graph | {"process": ()}
        replay = self.s.Receipt(self.s.Trace(self.initial.scope, "process", "rerun"), False)
        for trace in (self.initial, self.clean, self.replace(replay.trace, source="copy"),
                      self.replace(replay.trace, source="independent"),
                      self.replace(replay.trace, packet="control"), self.replace(replay.trace, direct=False)):
            self.s.learn(book, graph, reported, control, self.s.Receipt(trace, False), q, (">=",), "VETO")
        self.s.learn(book, graph, reported, control, replay, q, (">=",), "NO_CONTROL")
        self.s.learn(book, graph, reported, self.s.Receipt(self.clean, False), replay, q, (">=",), "VETO")
        self.s.learn(book, graph, reported, control, replay, q, (">",), "VETO")
        self.s.learn(book, graph, reported, control, replay, q, (">=",), "FIT")
        self.assertEqual(book.freeze(), {})
        self.s.learn(book, graph, reported, control, replay, q, (">=",), "VETO")
        self.assertEqual(book.freeze(), {"equal": 1})
        self.s.learn(book, graph, reported, control, replay, q, (">=",), "VETO")
        self.assertEqual(book.count["equal"], 1)


class TaskScaleTest(unittest.TestCase):
    def setUp(self):
        import task_scale
        from dataclasses import replace
        from task_scale_study import questions
        self.t, self.replace = task_scale, replace
        self.scopes = tuple(self.t.Scope("delivery", "r", q) for q in questions(100))
        self.known = [(a, b, not a) for a in (True, False) for b in (True, False)]
        self.rows = self.t.dictionary(self.known, self.known)

    def reader(self, row):
        def read(scope):
            i = self.scopes.index(scope)
            return self.t.Receipt(self.t.Trace(scope, "meter", str(i)), row[i])
        return read

    def test_exhaustive_roundtrip_without_repeated_questions(self):
        # Совпадение целей допускает несколько программ в одном листе.
        for rows in (self.rows, self.t.dictionary(None, self.known), self.t.dictionary()):
            for name, goal in self.t.TASKS.items():
                model = self.t.Scale(rows, name)
                costs = []
                for row in rows:
                    result = model.run(self.scopes, self.reader(row))
                    self.assertEqual(result.status, "READY")
                    self.assertEqual(model.decode(result.code), goal(row))
                    self.assertEqual(result.answer, goal(row))
                    self.assertEqual(result.code.size, len({r.trace.scope for r in result.receipts}))
                    costs.append(result.code.size)
                self.assertEqual(model.cost, (max(costs), sum(costs)))

    def test_equal_width_different_questions_and_domains(self):
        row = (True, False, False) * 2
        up, equal, wide = (self.t.Scale(self.rows, "above"), self.t.Scale(self.rows, "equal"),
                           self.t.Scale(self.t.dictionary(), "above"))
        a, b = [m.run(self.scopes, self.reader(row), budget=1) for m in (up, equal)]
        self.assertEqual((a.answer, b.answer), (True, False))
        self.assertEqual((a.receipts[0].trace.scope, b.receipts[0].trace.scope), self.scopes[:2])
        for wrong in (equal, wide):
            with self.assertRaises(ValueError):
                wrong.decode(a.code)
        for size, bits in ((2, 2), (0, 0), (1, 2), (1, -1), (True, 1)):
            with self.assertRaises(ValueError):
                up.decode(self.replace(a.code, size=size, bits=bits))

    def test_switch_only_when_worthwhile(self):
        for forms, expected in ((self.known, (64, 44, 44)), (None, (160, 112, 88))):
            rows = self.t.dictionary(forms, self.known)
            model = self.t.Scale(rows, "delivery_only")
            reads = []
            for mode in ("fixed", "early", "auto"):
                results = [model.run(self.scopes, self.reader(row), mode=mode) for row in rows]
                for result, row in zip(results, rows):
                    self.assertEqual(result.answer, any(a and not b for a, b in zip(row[:3], row[3:])))
                reads.append(sum(len(r.receipts) for r in results))
            self.assertEqual(tuple(reads), expected)

    def test_unknown_sign_does_not_inherit_missing_bit(self):
        # != и > совпадают на равенстве и выше. Под порогом ответы разные.
        greater = (True, False, False)
        unusual = (True, False, True) + greater
        open_model = self.t.Scale(self.t.dictionary(None, self.known), "profile")
        self.assertEqual(open_model.run(self.scopes, self.reader(unusual)).answer, unusual)
        self.assertEqual(open_model.run(self.scopes, self.reader(unusual), budget=4).status, "LIMIT")
        # Отрицательный контроль с ложной гарантией о составе словаря.
        closed = self.t.Scale(self.rows, "profile")
        self.assertEqual(closed.run(self.scopes, self.reader(unusual)).answer, greater + greater)

    def test_no_guess_on_limit_or_missing(self):
        model = self.t.Scale(self.rows, "profile")
        for reason, budget, read in (("LIMIT", 0, lambda s: self.fail()),
                                     ("LIMIT", 3, self.reader(self.rows[0])),
                                     ("MISSING", 4, lambda s: None)):
            r = model.run(self.scopes, read, budget=budget)
            self.assertEqual((r.status, r.code, r.answer), (reason, None, None))
        r = model.run(self.scopes, self.reader(self.rows[0]), budget=4)
        self.assertEqual(r.answer, self.rows[0])

    def test_wrong_origin_packet_and_non_boolean(self):
        model = self.t.Scale(self.rows, "profile")
        read = self.reader(self.rows[0])
        for change in (lambda r: self.replace(r, value=1),
                       lambda r: self.replace(r, trace=self.replace(r.trace, direct=False)),
                       lambda r: self.replace(r, trace=self.replace(r.trace, packet="repeat")),
                       lambda r: self.replace(r, trace=self.replace(r.trace,
                                              scope=self.replace(r.trace.scope, revision="old")))):
            self.assertEqual(model.run(self.scopes, lambda s: change(read(s))).status, "INVALID")
        with self.assertRaises(ValueError):
            model.run(self.scopes[::-1], lambda s: self.fail())
        with self.assertRaises(ValueError):
            self.t.dictionary([], self.known)
        with self.assertRaises(ValueError):
            self.t.dictionary([(0, True, False)], self.known)

    def test_best_fixed_even_if_order_is_chosen_afterwards(self):
        # Оценка на тех же 16 вариантах с неизвестным знаком доставки.
        # Для остановки всё ещё нужно исключить противоречия со всеми 32.
        from itertools import permutations
        domain = self.t.dictionary(None, self.known)
        task = self.t.TASKS["delivery_only"]
        rivals = {row: [s for s in domain if task(s) != task(row)] for row in self.rows}

        def price(order):
            total = 0
            for row, left in rivals.items():
                for bit in order:
                    total += 1
                    left = [s for s in left if s[bit] == row[bit]]
                    if not left:
                        break
            return total

        self.assertEqual(min(map(price, permutations(range(6)))), 56)
        model = self.t.Scale(domain, "delivery_only")
        results = [model.run(self.scopes, self.reader(row)) for row in self.rows]
        self.assertEqual(sum(r.code.size for r in results), 44)
        self.assertEqual({r.receipts[0].trace.scope for r in results}, {self.scopes[3]})
        for result in results:
            first, second = result.receipts[:2]
            self.assertEqual(second.trace.scope, self.scopes[2 if first.value else 0])
