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
import run_order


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


class OrderTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.order = self.root / "order.json"
        self.out = self.root / "result"
        self.job = dict(mode="build", project="demo", function="pick", inputs=["text", "text"], output="text",
                        examples=[[["К", "К"], "К"]], control=[[["", "СКРЫТО"], "СКРЫТО"]])
        self.save()

    def save(self):
        self.order.write_text(json.dumps(self.job, ensure_ascii=False))

    def submit(self, answer=None):
        return run_order.run(self.root, self.order, self.out, json.dumps(answer) if answer else None)

    def test_questions_survive_restart_and_wrong_answer(self):
        with patch("mixed.check_snapshot", side_effect=AssertionError):
            first = self.submit()
            self.assertEqual(first["question"]["inputs"], ["x", "y"])
            self.assertEqual(first, self.submit())
            self.assertEqual(self.submit([["wrong", "y"], "x"])["reason"], "wrong_question")
            self.assertEqual(self.submit([["x", "y"], True])["status"], "rejected")
            second = self.submit([["x", "y"], "x"])
            self.assertEqual(second["question"]["inputs"], ["", "x"])
            self.assertEqual(self.submit(), second)
            self.assertEqual(self.submit([["x", "y"], "x"])["reason"], "wrong_question")
        self.assertEqual(len(list(self.out.iterdir())), 2)
        for path in self.out.iterdir():
            self.assertNotIn("СКРЫТО", path.read_text())
        with patch("mixed.check_snapshot", return_value=dict(status="blocked")) as check:
            self.assertEqual(self.submit([["", "x"], "x"])["status"], "blocked")
            sources = check.call_args.args[1][2]
            self.assertIn(b'if (a != "") a else b', sources["Solution.kt"])
            self.assertIn(b'a if a != "" else b', sources["solution.py"])
        self.assertFalse((self.out / "result.zip").exists())

    def test_build_different_questions_stop_before_sandbox(self):
        question = run_order.mixed_repair.Question
        with patch("mixed_repair.infer", side_effect=[question(("x", "y")), question(("", "x"))]), \
                patch("mixed.check_snapshot", side_effect=AssertionError):
            self.assertEqual(self.submit(), dict(status="stopped", reason="question_disagreement"))
            self.assertFalse(any(self.out.iterdir()))

    def test_build_waits_for_explicit_resume_and_control_can_close_it(self):
        first = self.submit()
        self.assertEqual(self.submit([first["question"]["inputs"], "нет"])["retry"]["accepted"], 0)
        self.assertEqual(self.submit(), first)
        second = self.submit([first["question"]["inputs"], "x"])
        with patch("mixed.checked_boundary", side_effect=FileNotFoundError), patch("mixed.observe") as run:
            blocked = self.submit([second["question"]["inputs"], "x"])
            self.assertEqual(blocked, dict(status="blocked", reason="awaiting_resume", accepted=2))
            run.assert_not_called()
        for path in self.out.iterdir():
            self.assertNotIn("СКРЫТО", path.read_text())
        with patch("mixed.check_snapshot") as check:
            self.assertEqual(self.submit(), blocked)
            self.assertEqual(self.submit([second["question"]["inputs"], "x"])["status"], "rejected")
            check.assert_not_called()
            check.return_value = dict(status="mismatch", reason="control_only")
            self.assertEqual(run_order.run(self.root, self.order, self.out, resume=True)["status"], "mismatch")
            self.assertEqual(check.call_args.args[1][-1]["examples"][-1], [["", "x"], "x"])
            self.assertEqual(self.submit()["status"], "closed")
            self.assertEqual(check.call_count, 1)
        self.assertFalse((self.out / "result.zip").exists())

    def test_text_replay_rejects_another_question_and_another_input(self):
        self.submit()
        second = self.submit([["x", "y"], "x"])
        path = self.out / "question-1.json"
        original = path.read_bytes()
        first = json.loads(original)
        first["question"]["inputs"] = ["x", "z"]
        path.write_text(json.dumps(first))
        with patch("mixed.check_snapshot", return_value=dict(status="blocked")) as check:
            self.assertEqual(self.submit()["status"], "rejected")
            path.write_bytes(original)
            self.assertEqual(self.submit([second["question"]["inputs"], "x"])["accepted"], 2)
            ready = self.out / "ready-2.json"
            saved = json.loads(ready.read_bytes())
            saved["answers"][-1][0][1] = "подмена"
            ready.write_text(json.dumps(saved))
            self.assertEqual(run_order.run(self.root, self.order, self.out, resume=True)["status"], "rejected")
            self.assertEqual(check.call_count, 1)

    def test_repair_can_pause_between_questions_and_cancel_without_execution(self):
        shutil.copytree(project.HERE / "orders", self.root, dirs_exist_ok=True)
        self.order = self.root / "repair.json"
        self.job = json.loads(self.order.read_bytes())
        self.job["examples"] = [[["К", "К"], "К"]]
        self.save()
        with patch("mixed.checked_boundary", side_effect=[object(), None, object(), None]) as gate, \
                patch("mixed.observe", side_effect=AssertionError):
            first = self.submit()
            self.assertEqual(first["question"]["inputs"], ["x", "y"])
            self.assertEqual(self.submit([["x", "y"], "x"])["accepted"], 1)
            second = run_order.run(self.root, self.order, self.out, resume=True)
            self.assertEqual(second["question"]["inputs"], ["", "x"])
            self.assertEqual(self.submit()["question"], second["question"])
            self.assertEqual(self.submit([["", "x"], "x"])["accepted"], 2)
            self.assertEqual(run_order.run(self.root, self.order, self.out, cancel=True)["status"], "cancelled")
            self.assertEqual(gate.call_count, 4)
            self.assertEqual(self.submit()["status"], "closed")
        self.assertFalse((self.out / "result.zip").exists())
        self.assertEqual(json.loads((self.out / "closed.json").read_bytes())["answers"],
                         [[["x", "y"], "x"], [["", "x"], "x"]])

    def test_text_cancel_and_stale_waiting_repair(self):
        self.submit()
        with patch("mixed.check_snapshot", side_effect=AssertionError):
            self.assertEqual(run_order.run(self.root, self.order, self.out, cancel=True)["status"], "cancelled")
        self.out = self.root / "repair"
        shutil.copytree(project.HERE / "orders", self.root, dirs_exist_ok=True)
        self.order = self.root / "repair.json"
        with patch("mixed.checked_boundary", side_effect=[object(), None]) as gate:
            self.assertEqual(self.submit()["question"]["inputs"], ["", "x"])
            self.assertEqual(self.submit([["", "x"], "x"])["accepted"], 1)
            (self.root / "Pick.kt").write_text("changed")
            self.assertEqual(run_order.run(self.root, self.order, self.out, resume=True)["status"], "stale")
            self.assertEqual(gate.call_count, 2)

    def test_no_control_in_inference_or_result_on_failure(self):
        with patch("run_order.build", wraps=run_order.build) as build:
            self.submit()
            self.assertNotIn("СКРЫТО", str(build.call_args))
        self.job["control"][0][1] = "новый"
        self.save()
        self.assertEqual(self.submit([["x", "y"], "x"]), dict(status="stale"))

    def test_stale_source_before_answer(self):
        shutil.copytree(project.HERE / "orders", self.root, dirs_exist_ok=True)
        self.order = self.root / "repair.json"
        question = dict(status="stopped", reason="needs_example", question={"inputs": ["", "x"], "output": "text", "focus": "empty_input"})
        with patch("mixed.check_snapshot", return_value=question) as check:
            self.assertEqual(self.submit(), question)
            (self.root / "Pick.kt").write_text("changed")
            self.assertEqual(self.submit([["", "x"], "x"]), dict(status="stale"))
            check.assert_called_once()
        self.assertFalse((self.out / "result.zip").exists())

    def test_stale_before_publication(self):
        def changed(*args):
            self.order.write_text(self.order.read_text() + "\n")
            return dict(status="passed"), b"obsolete"
        with patch("run_order.evaluate", side_effect=changed):
            self.assertEqual(self.submit(), dict(status="stale"))
        self.assertFalse(any(self.out.iterdir()))

    def test_missing_bad_or_overlapping_control(self):
        with patch("mixed.check_snapshot", side_effect=AssertionError):
            for bad in ([], None, [[["К", "К"], "К"]], [[["X", "Y"], 1]]):
                self.job["control"] = bad
                self.save()
                self.assertEqual(self.submit()["status"], "rejected")
            del self.job["control"]
            self.save()
            self.assertEqual(self.submit()["status"], "rejected")
        self.assertFalse(any(self.out.iterdir()))

    def test_no_overwrite_and_no_path_escape(self):
        self.out.mkdir()
        (self.out / "result.zip").write_bytes(b"keep")
        self.assertEqual(self.submit()["status"], "closed")
        self.assertEqual((self.out / "result.zip").read_bytes(), b"keep")
        self.out = self.root / "other"
        self.job.update(mode="repair", files=["../a.kt", "b.py"])
        self.save()
        self.assertEqual(self.submit()["status"], "rejected")
        (self.root / "a.kt").symlink_to(self.order)
        self.job.update(files=["a.kt", "b.py"])
        (self.root / "b.py").write_text("other")
        self.save()
        self.assertEqual(self.submit()["status"], "rejected")

    def test_no_rule_or_bad_function_name(self):
        self.job.update(examples=[[["a", "b"], "c"]])
        self.save()
        self.assertEqual(self.submit()["reason"], "no_unique_rule")
        self.job.update(function="g()\nfun other")
        self.save()
        self.assertEqual(self.submit()["status"], "rejected")

    def test_repair_report_in_verified_copy_only(self):
        import zipfile
        shutil.copytree(project.HERE / "orders", self.root, dirs_exist_ok=True)
        self.order = self.root / "repair.json"
        files = [self.root / name for name in ("Pick.kt", "pick.py", "repair.json")]
        old = [p.read_bytes() for p in files]
        job, sources, _ = run_order.load(self.order)
        answers = [[["", "x"], "x"]]
        spec = run_order.contract(job, sources, answers)
        updated = sources["Solution.kt"].replace(b'"?"', b'if (a != "") a else b')
        new = {**sources, "Solution.kt": updated}
        result = dict(status="passed", language="kotlin", revision=spec["revision"], witness=1,
                      before=dict(total=2, kotlin=0, python=2),
                      repair=dict(path="Solution.kt", source=updated.decode(),
                                  revision=project.describe(job["project"], run_order.FILES, new)[1]),
                      open=dict(total=2, kotlin=2, python=2), control=dict(total=2, kotlin=2, python=2))
        question = dict(status="stopped", reason="needs_example", question={"inputs": ["", "x"], "output": "text", "focus": "empty_input"})
        with patch("mixed.check_snapshot", side_effect=[question, dict(result, witness=9),
                   dict(result, control=dict(total=2, kotlin=1, python=2)), result]):
            self.assertEqual(self.submit(), question)
            for _ in range(2):
                self.assertEqual("rejected", self.submit(answers[0])["status"])
                self.assertFalse((self.out / "result.zip").exists())
            report = self.submit(answers[0])
        self.assertEqual("passed", report["status"])
        self.assertEqual(report["change"]["example"], 1)
        self.assertNotIn("if (a", str(report))
        with zipfile.ZipFile(self.out / "result.zip") as archive:
            text = archive.read("repair.txt").decode()
            self.assertIn("Pick.kt", text)
            self.assertIn("0/2", text)
            self.assertIn(updated.decode().strip(), text)
            self.assertNotIn("Ю", text)
            self.assertEqual(archive.read("solution.py"), sources["solution.py"])
            self.assertEqual(archive.read("Solution.kt"), updated)
        self.assertEqual(old, [p.read_bytes() for p in files])
        self.assertEqual("closed", self.submit()["status"])

    def test_waiting_file_cannot_claim_success(self):
        self.submit()
        path = self.out / "question-1.json"
        state = json.loads(path.read_bytes())
        state["report"] = dict(status="passed", repair="unverified")
        path.write_text(json.dumps(state))
        result = self.submit()
        self.assertEqual(result["status"], "stopped")
        self.assertNotIn("repair", result)
        self.assertFalse((self.out / "result.zip").exists())


class HypothesisTest(unittest.TestCase):
    """Только логика заказа. Ответы исполнителей заданы, изоляцию это не проверяет."""

    def setUp(self):
        import hypothesis
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        shutil.copytree(project.HERE / "example", self.root / "sample")
        self.manifest = self.root / "sample/project.json"
        self.controls = self.root / "controls.json"
        shutil.copy(project.HERE / "controls.json", self.controls)
        self.args = self.manifest, "contract.json", self.controls, None
        self.plan = hypothesis.prepare(*self.args)[2]
        self.granted = True

    def probe(self, plan=None):
        import hypothesis
        return hypothesis.probe(self.root, *self.args, plan or self.plan["plan"], lambda: self.granted)

    def test_plan_needs_no_sandbox_and_does_not_authorize_execution(self):
        import hypothesis
        with patch("mixed.checked_boundary", side_effect=AssertionError):
            self.assertEqual(self.plan["inputs"], [""])
            self.assertEqual("planned", self.plan["status"])
            self.assertEqual("stale", self.probe("wrong")["status"])
            self.granted = False
            self.assertEqual("revoked", self.probe()["status"])
            with self.assertRaises(ValueError):
                hypothesis.prepare(*self.args[:-1], 3)

    def test_modified_control_invalidates_plan(self):
        control = mixed.read_controls(self.controls)
        control["examples"][0][1] = "changed"
        self.controls.write_text(json.dumps(control))
        with patch("mixed.checked_boundary", side_effect=AssertionError):
            self.assertEqual({"status": "stale"}, self.probe())

    def test_no_stand_no_evidence(self):
        with patch("mixed.execute", side_effect=AssertionError):
            self.assertEqual({"status": "blocked"}, self.probe())

    @staticmethod
    def answer(boundary, lang, target, sources, inputs, kind):
        return ["Привет, " + row[0] + "!" for row in inputs]

    def test_visible_example_does_not_override_control(self):
        def answer(boundary, lang, target, sources, inputs, kind):
            values = self.answer(boundary, lang, target, sources, inputs, kind)
            if lang == "python" and inputs[0][0] != "":
                values[0] = "control-private"
            return values
        with patch("mixed.checked_boundary"), patch("mixed.execute", side_effect=answer) as run:
            report = self.probe()
            self.assertEqual(4, run.call_count)
        self.assertEqual("mismatch", report["status"])
        self.assertEqual(report["expected"], report["observed"]["python"])
        self.assertTrue(report["candidate"]["matched"]["python"])
        self.assertFalse(report["candidate"]["control_passed"]["python"])
        self.assertTrue(report["candidate"]["control_passed"]["kotlin"])
        for secret in ("control-private", "Ёж", "A\tB"):
            self.assertNotIn(secret, str(report))
        for value in ("Привет", "greet", "Greeting.kt", self.plan["revision"]):
            self.assertNotIn(value, str(report["candidate"]))

    def test_revocation_and_change_stop_before_second_invocation(self):
        for reason in ("revoked", "stale"):
            self.granted = True
            def change(*args):
                if reason == "revoked":
                    self.granted = False
                else:
                    (self.manifest.parent / "greeting.py").write_text("")
                return self.answer(*args)
            with patch("mixed.checked_boundary"), patch("mixed.execute", side_effect=change) as run:
                self.assertEqual({"status": reason}, self.probe())
                self.assertEqual(1, run.call_count)

    def test_failed_runtime_does_not_produce_observation(self):
        with patch("mixed.checked_boundary"), patch("mixed.execute", return_value={"status": "unsupported"}):
            self.assertEqual({"status": "unsupported"}, self.probe())


class ProjectRepairTest(unittest.TestCase):
    """Эти тесты проверяют отбор и выдачу. Реальный запуск обоих языков в accept_mixed."""

    def setUp(self):
        import repair_project
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.sample = self.root / "sample"
        shutil.copytree(project.HERE / "expenses", self.sample)
        self.args = (self.sample / "python/project.json", self.sample / "tests.json",
                     self.sample / "controls.json")
        self.repair = repair_project.repair
        with patch("mixed.checked_boundary") as boundary:
            plan = self.repair(*self.args)
            boundary.assert_not_called()
        self.options = dict(stand=self.root, confirm=plan["plan"], out=self.root)
        self.original = [0, 0, 0, 4, False, "a - b"]
        self.partial = [200, 0, 0, 10, False, "a - b"]
        self.correct = [200, 200, 0, 10, True, "a - b"]

    def attempt(self, values, status, **options):
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=values) as run:
            report = self.repair(*self.args, **{**self.options, **options})
        self.assertEqual(report["status"], status, report)
        if status != "verified":
            self.assertFalse((self.root / "result.zip").exists())
        return report, run

    def test_repair_two_files_and_withhold_control(self):
        import zipfile
        values = [self.original, self.partial, self.correct, self.correct, [13, 0, 8]]
        report, run = self.attempt(values, "verified")
        self.assertEqual(report["trials"], 2)
        self.assertEqual(report["changes"][0]["chain"], ["payable", "subtotal"])
        for call in run.call_args_list:
            payload = call.args[2]
            self.assertEqual(set(payload), {"language", "program", "tests"})
            self.assertTrue(all(len(row) == 2 for row in payload["tests"]))
        self.assertEqual([len(c.args[2]["tests"]) for c in run.call_args_list], [6, 6, 6, 6, 3])
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertEqual(z.read("project/app.py"), (self.sample / "python/app.py").read_bytes())
            self.assertIn(b"return a + b", z.read("project/amounts.py"))
            self.assertIn(b"amount >= limit", z.read("project/limits.py"))
            self.assertNotIn(b"9, 4, 13", b"".join(z.read(n) for n in z.namelist()))

    def predicate(self):
        folder = self.args[0].parent
        (folder / "app.py").write_text("def divisible(x): return x % 3 != 0")
        self.args[1].write_text('[["divisible",[6],true],["divisible",[5],false]]')
        self.args[2].write_text('[["divisible",[0],true],["divisible",[7],false]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        return [[False,True], [True,True], [False,False]]

    def test_partial_arithmetic_replaced_by_one_comparison(self):
        import zipfile
        values = self.predicate()
        correct = [True,False]
        report, run = self.attempt(values + [correct] * 3, "verified")
        self.assertEqual(report["revisit"], dict(trial=3, matched=True, returned=[1]))
        self.assertEqual(report["trials"], 3)
        change, = report["changes"]
        self.assertEqual((change["old"], change["new"], change["fixed"]), ("!=", "==", [1,2]))
        variants = [call.args[2]["program"]["app.py"].split("return ")[1] for call in run.call_args_list]
        self.assertEqual(variants, ["x % 3 != 0", "x * 3 != 0", "x * 3 == 0"] + ["x % 3 == 0"]*3)
        with zipfile.ZipFile(self.root / "result.zip") as archive:
            self.assertIn(b"x % 3 == 0", archive.read("project/app.py"))
            self.assertIn("пробы № 3", archive.read("repair.txt").decode())
        self.assertIn("x % 3 != 0", (self.args[0].parent / "app.py").read_text())

    def test_partial_revisit_control_is_final_and_budget_is_shared(self):
        values = self.predicate()
        correct = [True,False]
        report, run = self.attempt(values + [correct, correct, [False,False]], "control_failed")
        self.assertEqual((report["trials"], run.call_count), (3, 6))
        self.assertEqual(run.call_args.args[2]["tests"][0][1], [0])
        with patch("repair_project.TRIALS", 2):
            report, run = self.attempt(values, "no_progress")
            self.assertEqual((report["trials"], run.call_count), (2, 3))
            self.assertNotIn("revisit", report)

    def test_partial_revisit_does_not_replace_one_partial_with_another(self):
        values = self.predicate()
        report, run = self.attempt(values + [[False,False]], "no_progress")
        self.assertFalse(report["revisit"]["matched"])
        self.assertEqual(run.call_count, 4)
        for option in (dict(self_correct=False), dict(urgent=True), dict(high_cost=True)):
            plan = self.repair(*self.args, **option)
            report, run = self.attempt(values, "no_progress", confirm=plan["plan"], **option)
            self.assertNotIn("revisit", report)
            self.assertEqual(run.call_count, 3)

    def test_partial_revisit_after_extracting_a_local(self):
        values = self.predicate()
        code = "def divisible(x):\n    rest = x % 3\n    return rest != 0"
        source = self.args[0].parent / "app.py"
        source.write_text(code)
        plan = self.repair(*self.args)
        report, run = self.attempt(values + [[True,False]] * 3, "verified", confirm=plan["plan"])
        self.assertEqual(report["revisit"], dict(trial=3, matched=True, returned=[1]))
        change, = report["changes"]
        self.assertEqual((change["line"], change["old"], change["new"]), (3, "!=", "=="))
        self.assertEqual(run.call_args.args[2]["program"]["app.py"], code.replace("!=", "=="))
        self.assertEqual(source.read_text(), code)

    def test_revisit_two_kotlin_sites_at_the_same_column(self):
        import repair_project
        code = b"fun check(x: Int): Boolean {\n    val a = x % 3\n    return  a != 0\n}"
        src = {"Part.kt": code}
        public = [["check", [6], True], ["check", [5], False]]
        functions, paths = repair_project.analyze("kotlin", src, public)
        repair_project.focus("kotlin", src, functions, paths, {0, 1})
        (_, first), (_, other) = repair_project.candidates(functions, paths, {0, 1}, set())
        sites = functions["check"][1]["sites"]
        self.assertEqual(first["column"], other["column"])
        boards = repair_project.RepairBoards(paths, {1}, [])
        self.assertTrue(boards.competing_edits([first], other, {0}, {0,1}, functions))
        for extra in (dict(kind="edit"), dict(kind="call")):
            sites.append(extra)
            self.assertFalse(boards.competing_edits([first], other, {0}, {0,1}, functions))
            sites.pop()

    def test_revisit_does_not_ignore_other_regressions(self):
        from repair_project import RepairBoards
        boards = RepairBoards([{"check": 0}] * 2, {1}, [])
        functions = {"check": ("app.py", dict(sites=[]))}
        first = dict(function="check", line=4, column=12)
        other = dict(first, column=18)
        for change in (dict(other, line=5), dict(other, action="swap_operands")):
            self.assertFalse(boards.competing_edits([first], change, {0}, {0,1}, functions))
        for remaining in ({0, 1}, {2}, {0, 2}, set()):
            self.assertFalse(boards.competing_edits([first], other, remaining, {0,1}, functions))

    def direct_dependency(self):
        values = self.predicate()
        folder = self.args[0].parent
        (folder / "amounts.py").write_text("def rest(x): return x % 3")
        (folder / "app.py").write_text("from amounts import rest\ndef divisible(x): return rest(x) != 0")
        self.options["confirm"] = self.repair(*self.args)["plan"]
        return values

    def test_cross_file_revisit_restores_dependency_and_keeps_control(self):
        import zipfile
        values = self.direct_dependency()
        correct = [True,False]
        report, run = self.attempt(values + [correct] * 3, "verified")
        self.assertEqual(report["revisit"], dict(trial=3, matched=True, returned=[1],
                                                 dependency=["divisible", "rest"]))
        change, = report["changes"]
        self.assertEqual((change["function"], change["old"], change["new"]), ("divisible", "!=", "=="))
        self.assertEqual([call.args[2]["program"]["amounts.py"][-3:] for call in run.call_args_list],
                         ["% 3", "* 3", "* 3", "% 3", "% 3", "% 3"])
        with zipfile.ZipFile(self.root / "result.zip") as archive:
            self.assertEqual(archive.read("project/amounts.py"), (self.args[0].parent / "amounts.py").read_bytes())
            self.assertIn("divisible → rest", archive.read("repair.txt").decode())

    def test_cross_file_revisit_cannot_extend_budget_or_override_caution(self):
        values = self.direct_dependency()
        for option in (dict(urgent=True), dict(high_cost=True), dict(self_correct=False)):
            plan = self.repair(*self.args, **option)
            report, run = self.attempt(values, "no_progress", confirm=plan["plan"], **option)
            self.assertNotIn("revisit", report)
            self.assertEqual(run.call_count, 3)
        with patch("repair_project.TRIALS", 2):
            report, run = self.attempt(values, "no_progress")
            self.assertNotIn("revisit", report)
        report, run = self.attempt(values + [[True,False], [True,False], [False,False]], "control_failed")
        self.assertEqual((report["trials"], run.call_count), (3, 6))

    def test_no_detour_when_the_dependency_itself_is_wrong(self):
        self.direct_dependency()
        self.args[1].write_text('[["divisible",[6],true],["divisible",[5],true]]')
        self.args[2].write_text('[["divisible",[0],false],["divisible",[7],true]]')
        plan = self.repair(*self.args)
        report, _ = self.attempt([[False,True], [True,True], [True,True], [False,True]],
                                 "verified", confirm=plan["plan"])
        self.assertEqual(report["trials"], 1)
        self.assertNotIn("revisit", report)
        self.assertEqual(report["changes"][0]["function"], "rest")

    def test_kotlin_revisit_uses_the_parsed_call_across_files(self):
        import repair_project
        src = {"App.kt": b"fun check(x: Int): Boolean = rest(x) != 0",
               "Calc.kt": b"fun rest(x: Int): Int = x % 3"}
        public = [["check", [6], True], ["check", [5], False]]
        functions, paths = repair_project.analyze("kotlin", src, public)
        repair_project.focus("kotlin", src, functions, paths, {0, 1})
        (_, first), (_, other) = repair_project.candidates(functions, paths, {0, 1}, set())
        boards = repair_project.RepairBoards(paths, {1}, [])
        self.assertTrue(boards.competing_edits([first], other, {0}, {0,1}, functions))
        self.assertFalse(boards.competing_edits([other], first, {0}, {0,1}, functions))

    def test_revisit_only_at_one_direct_edge_and_one_failed_entry(self):
        from repair_project import RepairBoards
        first, other = dict(function="rest"), dict(function="check")
        op, call = dict(kind="edit"), dict(kind="call", name="rest")
        def permitted(parent, child, root="check"):
            boards = RepairBoards([{root: 0}, {"check": 0}], {1}, [])
            functions = {"rest": ("b.py", dict(sites=child)), "check": ("a.py", dict(sites=parent))}
            return boards.competing_edits([first], other, {0}, {0,1}, functions)
        self.assertTrue(permitted([op, call], [op]))
        self.assertFalse(permitted([op, call], [op], "rest"))
        self.assertFalse(permitted([op, dict(call, name="elsewhere")], [op]))
        self.assertFalse(permitted([op, call, call], [op]))
        self.assertFalse(permitted([op, call, op], [op]))
        self.assertFalse(permitted([op, call], [op, op]))
        self.assertFalse(permitted([op, call], [op, call]))

    def connected(self):
        # Одна правка меняет число, но ни одного расхождения не снимает.
        # Нужны обе функции. Третий вход должен оставаться верным.
        folder = self.args[0].parent
        (folder / "amounts.py").write_text("def area(a, b): return a // b")
        (folder / "app.py").write_text("from amounts import area\ndef volume(a, b, c): return area(a, b) // c")
        self.args[1].write_text('[["volume",[12,3,2],72],["volume",[24,4,3],288],["volume",[7,1,1],7]]')
        self.args[2].write_text('[["volume",[11,2,3],66]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        self.before = [2, 2, 7]
        self.area = [18, 32, 7]
        self.volume = [8, 18, 7]
        self.both = [72, 288, 7]
        return [self.before, self.area, self.volume]

    def fork(self):
        folder = self.args[0].parent
        (folder / "amounts.py").write_text("def left(a, b): return a // b\ndef right(c, d): return c // d")
        (folder / "app.py").write_text(
            "from amounts import left, right\ndef total(a, b, c, d): return left(a,b) // right(c,d)")
        self.args[1].write_text('[["total",[2400,2,60,3],864000],["total",[1200,3,40,2],288000]]')
        self.args[2].write_text('[["total",[144,3,2,2],1728]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        # Общий исходник, три одиночные замены, обе ветви, слияние, две отмены.
        self.complete = [864000, 288000]
        return [[60, 20], [240, 180], [6, 5], [24000, 8000], [26, 45],
                self.complete, [96000, 72000], [216000, 32000]]

    def call_case(self, body="v", extra="", more=None):
        folder = self.args[0].parent
        code = ("def advance(x: int) -> int: return x + 1\n"
                "def start(n: int) -> int: return advance(n)\n"
                f"def resume(v: int) -> int:\n    return {body}\n" + extra)
        (folder / "app.py").write_bytes(code.replace("\n", "\r\n").encode())
        self.args[0].write_text(json.dumps(dict(project="counter", languages=["python"], files=["app.py"])))
        self.open_calls = [[fn, [n], n + 1] for fn in ("resume", "start", "advance") for n in (3, 10)]
        self.open_calls += [["advance", [4], 5], ["advance", [11], 12]] + (more or [])
        self.args[1].write_text(json.dumps(self.open_calls))
        self.args[2].write_text('[["resume",[-1],0],["resume",[1],2]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        return [r[2] for r in self.open_calls]

    def test_missing_call_and_duplicate_must_both_restore_one_step(self):
        import zipfile
        for body, outputs, action in [("v", [3, 10], "restore_call"), ("advance(advance(v))", [5, 12], "remove_repeat")]:
            with self.subTest(body=body):
                good = self.call_case(body)
                before = project.read_snapshot(self.args[0])
                report, run = self.attempt([outputs + good[2:], good, good, [0, 2]], "verified")
                self.assertEqual(4, run.call_count)
                self.assertEqual(1, report["trials"])
                change, = report["changes"]
                self.assertEqual((action, "start", "advance", [1, 2]),
                                 (change["action"], change["mirror"], change["step"], change["examples"]))
                self.assertEqual(before, project.read_snapshot(self.args[0]))
                with zipfile.ZipFile(self.root / "result.zip") as z:
                    expected = (self.args[0].parent / "app.py").read_bytes().replace(
                        ("    return " + body).encode(), b"    return advance(v)")
                    self.assertEqual(expected, z.read("project/app.py"))
                    self.assertIn("advance", z.read("repair.txt").decode())
                (self.root / "result.zip").unlink()

    def test_equivalent_call_path_is_untouched(self):
        good = self.call_case("v + 1")
        _, run = self.attempt([good], "no_failure")
        self.assertEqual(1, run.call_count)

    def test_trace_needs_one_supported_step_and_two_witnesses(self):
        good = self.call_case(extra="def nextstep(x: int) -> int: return x + 1\n"
                              "def other(x: int) -> int: return nextstep(x)\n",
                              more=[[fn, [x], x+1] for fn in ("other", "nextstep") for x in (3, 10)])
        self.attempt([[3, 10] + good[2:]], "no_progress")
        good = self.call_case()
        self.attempt([[3, 11] + good[2:]], "no_progress")
        self.attempt([[3, 9] + good[2:]], "no_progress")

    def test_double_call_cannot_use_controls_to_supply_missing_checkpoint(self):
        import call_mirror
        import repair_project
        good = self.call_case("advance(advance(v))")
        _, _, original, _, public, _, _ = repair_project.read(*self.args)
        functions, paths = repair_project.analyze("python", original, public)
        values = [5, 12] + good[2:]
        def find(rows):
            return call_mirror.proposal("python", original, functions, rows, {0, 1}, values, paths)
        self.assertIsNotNone(find(public))
        self.assertIsNone(find(public[:-1]))
        values[0] = 4
        self.assertIsNone(find(public))

    def test_trace_never_publishes_partial_stale_or_failed_result(self):
        good = self.call_case()
        before = [3, 10] + good[2:]
        self.attempt([before, [4, 10] + good[2:]], "no_progress")
        self.attempt([before, good, good, [0, 3]], "control_failed")
        self.attempt([before, good, before], "unstable")
        with patch("repair_project.TRIALS", 0):
            self.attempt([before], "limit")
        self.args[1].write_text(json.dumps(self.open_calls[:-1]))
        self.attempt([], "stale")

    def test_kotlin_call_sites_include_nested_calls(self):
        import call_mirror
        import repair_project
        good = self.call_case()
        original = {"Main.kt": ("fun advance(x: Int): Int = x + 1\n"
                    "fun start(n: Int): Int = advance(n)\n"
                    "fun resume(v: Int): Int = advance(advance(v))").encode()}
        functions, paths = repair_project.analyze("kotlin", original, self.open_calls)
        repair_project.focus("kotlin", original, functions, paths, {0, 1})
        _, change = call_mirror.proposal("kotlin", original, functions, self.open_calls, {0, 1}, [5, 12]+good[2:], paths)
        self.assertEqual("remove_repeat", change["action"])
        self.assertEqual("advance(v)", change["new"])

    def mirror_case(self, peer=True):
        folder = self.args[0].parent
        (folder / "amounts.py").write_bytes(
            b"def balance(total: int, paid: int) -> int:\r\n    return paid - total\r\n")
        (folder / "app.py").write_text("def left(a: int, b: int) -> int: return a - b")
        self.args[0].write_text(json.dumps(dict(project="balance", languages=["python"],
                                               files=["amounts.py", "app.py"])))
        cases = [["balance", [11, 3], 8], ["balance", [2, 7], -5]]
        if peer:
            cases += [["left", [11, 3], 8], ["left", [2, 7], -5]]
        self.args[1].write_text(json.dumps(cases))
        self.args[2].write_text('[["balance",[10,10],0],["balance",[5,8],-3]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]

    def test_passing_peer_moves_reversal_first_and_preserves_original(self):
        import zipfile
        self.mirror_case()
        before = project.read_snapshot(self.args[0])
        correct = [8, -5, 8, -5]
        report, run = self.attempt([[-8, 5, 8, -5], correct, correct, [0, -3]], "verified")
        self.assertEqual(1, report["trials"])
        self.assertEqual("left", report["changes"][0]["mirror"])
        self.assertEqual("swap_operands", report["changes"][0]["action"])
        self.assertEqual(before, project.read_snapshot(self.args[0]))
        self.assertEqual(4, run.call_count)
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertIn("Порядок подсказала функция left", z.read("repair.txt").decode())
            for path in ["amounts.py", "app.py"]:
                original = (self.args[0].parent / path).read_bytes()
                self.assertEqual(original.replace(b"paid - total", b"total - paid"), z.read("project/"+path))

    def test_no_peer_preserves_ordinary_order(self):
        self.mirror_case(False)
        report, run = self.attempt([[-8, 5], [14, 9], [33, 14], [8, -5], [8, -5], [0, -3]], "verified")
        self.assertEqual(3, report["trials"])
        self.assertNotIn("mirror", report["changes"][0])
        self.assertIn("paid + total", run.call_args_list[1].args[2]["program"]["amounts.py"])

    def test_mirror_prediction_can_fail_and_control_cannot_rescue_it(self):
        self.mirror_case()
        original = [-8, 5, 8, -5]
        correct = [8, -5, 8, -5]
        self.attempt([original, correct, correct, [0, 3]], "control_failed")
        self.attempt([original, [8, 5, 8, -5], original, original], "no_progress")
        self.attempt([original, [8, -5, 0, -5], original, original], "no_progress")
        with patch("repair_project.TRIALS", 0):
            self.attempt([original], "limit")

    def test_mirror_needs_two_distinguishing_inputs_and_exact_shape(self):
        import operand_mirror
        import repair_project
        self.mirror_case()
        _, _, original, _, public, _, _ = repair_project.read(*self.args)
        functions, paths = repair_project.analyze("python", original, public)
        repair_project.focus("python", original, functions, paths, {0, 1})

        def propose(rows=public, failed={0, 1}, values=(-8, 5, 8, -5)):
            return list(operand_mirror.proposals("python", original, functions, rows, failed, values, set()))
        self.assertFalse(propose(failed={0}))
        self.assertNotIn("mirror", propose(values=(-8, 5, True, -5))[0][1])
        self.assertFalse(propose(values=(-8, 0, 8, -5)))
        self.assertNotIn("mirror", propose(failed={0, 1, 2})[0][1])
        self.assertNotIn("mirror", propose(rows=public[:3])[0][1])
        for invalid in [b"paid - paid", b"paid - total + 1", b"paid - total # text", b"call(paid) - total"]:
            original["amounts.py"] = b"def balance(total: int, paid: int) -> int:\n    return " + invalid
            self.assertFalse(propose())

    def test_kotlin_mirror_uses_parameter_roles_and_real_operator_position(self):
        import operand_mirror
        import repair_project
        source = ("fun quotient(total: Int, count: Int): Int = count / total\n"
                  "fun ratio(x: Int, y: Int): Int = x / y\n")
        original = {"Ratio.kt": source.encode()}
        cases = [["quotient", [-7, 2], -3], ["quotient", [12, 4], 3],
                 ["ratio", [-7, 2], -3], ["ratio", [12, 4], 3]]
        functions, paths = repair_project.analyze("kotlin", original, cases)
        failed = {0, 1}
        repair_project.focus("kotlin", original, functions, paths, failed)
        def proposals(used):
            return list(operand_mirror.proposals("kotlin", original, functions, cases, failed, [0, 0, -3, 3], used))
        (key, change), = proposals(set())
        self.assertEqual("ratio", change["mirror"])
        self.assertEqual(source.replace("count / total", "total / count").encode(),
                         repair_project.edited(original, [change])["Ratio.kt"])
        self.assertFalse(proposals({key}))
        cases[0] = ["quotient", [-7, 0], -3]
        self.assertFalse(proposals(set()))

    def test_reversal_respects_integer_semantics(self):
        import operand_mirror
        value = operand_mirror.value
        self.assertEqual(-1, value("kotlin", "/", -3, 2))
        self.assertEqual(-2, value("python", "//", -3, 2))
        self.assertEqual(-1, value("kotlin", "%", -3, 2))
        self.assertEqual(1, value("python", "%", -3, 2))
        self.assertIsNone(value("kotlin", "/", 2, 0))
        self.assertEqual(-2147483648, value("kotlin", "-", 2147483647, -1))

    def nested(self):
        args = self.args
        code = ("def left(a: int, b: int) -> int: return a // b\n"
                "def right(c: int, d: int) -> int: return c // d\n"
                "def inner(a: int, b: int, c: int, d: int) -> int: return left(a,b) // right(c,d)\n"
                "def other(e: int, f: int) -> int: return e // f\n"
                "def total(a: int, b: int, c: int, d: int, e: int, f: int) -> int: return inner(a,b,c,d) // other(e,f)")
        (args[0].parent / "amounts.py").write_text(code)
        args[0].write_text(json.dumps(dict(project="nested", languages=["python"], files=["amounts.py"])))
        args[1].write_text('[["total",[24000,2,60,3,12,2],207360000],["total",[12000,3,40,2,12,3],103680000]]')
        args[2].write_text('[["total",[144,3,2,2,4,2],13824]]')
        self.options["confirm"] = self.repair(*args)["plan"]
        # Ответы стенда для пяти одиночных проб, общей пробы и пяти отмен.
        def answers(mask):
            def op(i, x, y):
                return x * y if mask & (1 << i) else x // y
            return [op(4, op(2, op(0, a, b), op(1, c, d)), op(3, e, f))
                    for _, (a, b, c, d, e, f), _ in json.loads(args[1].read_text())]
        return [answers(i) for i in [0, 1, 2, 4, 8, 16, 31, 15, 23, 27, 29, 30, 31]]

    def test_nested_repairs_need_every_omission(self):
        import zipfile
        values = self.nested()
        before = project.read_snapshot(self.args[0])
        with patch("repair_project.TRIALS", 10):
            self.attempt(values[:-2], "limit")
        self.attempt(values + [[0]], "control_failed")
        report, run = self.attempt(values + [[13824]], "verified")
        self.assertEqual(14, run.call_count)
        self.assertEqual(11, report["trials"])
        self.assertEqual(5, report["omission_trials"])
        self.assertEqual([["inner", "total"]] * 5, [c["joins"] for c in report["changes"]])
        self.assertEqual(before, project.read_snapshot(self.args[0]))
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertIn("inner → total", z.read("repair.txt").decode())
            self.assertNotIn(b"//", z.read("project/amounts.py"))

    def test_simple_fork_before_coincidental_cross_level_match(self):
        import compare_chains
        import compare_nested
        # Вместо первой и второй функций можно было бы взять четвёртую
        # и пятую. На открытом входе такая подмена осталась бы незаметной.
        controls = [([int(i == j) for j in range(5)], 1 if i < 3 else -1) for i in range(5)]
        status, _ = compare_chains.play(compare_nested.fixture(False), [3, 5, 7, 3, 5],
                                        7, controls, True, True)
        self.assertEqual("verified", status)

    def test_shared_inner_result_and_all_six_positions(self):
        import compare_chains
        import compare_nested
        factors = [6, 10, 14, 11, 13, 17]
        controls = [([int(i == j) for j in range(6)], 1) for i in range(6)]
        self.assertEqual(("verified", 13), compare_chains.play(
            compare_nested.fixture(True), factors, sum(factors), controls, True, True))

    def test_nested_needs_common_row_and_real_calls(self):
        import compare_nested
        import repair_project as repair
        functions, routes = compare_nested.fixture(True)
        boards = repair.RepairBoards(routes * 2, {0, 1}, [0, 0], expected=[6, 6])
        for move in repair.candidates(functions, routes, {0}, set()):
            boards.observe(move, [1, 0] if int(move[1]["function"]) < 3 else [0, 1])
        boards.index_forks(functions)
        self.assertTrue(boards.nested)
        self.assertFalse(list(boards.nested_moves()))
        functions["5"][1]["sites"][-1]["name"] = "3"
        other = repair.RepairBoards(routes, {0}, [0], expected=[6])
        for move in repair.candidates(functions, routes, {0}, set()):
            other.observe(move, [1])
        other.index_forks(functions)
        self.assertFalse(other.nested)

    def test_fresh_copy_after_inner_fork_then_outer_repair(self):
        import zipfile
        values = self.fork()
        folder = self.args[0].parent
        with (folder / "app.py").open("a") as out:
            out.write("\ndef cost(a, b, c, d, e): return total(a,b,c,d) // e")
        self.args[1].write_text('[["total",[2400,2,60,3],864000],["cost",[1200,3,40,2,2],576000]]')
        self.args[2].write_text('[["cost",[144,3,2,2,2],3456]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        first = [[a, b // 2] for a, b in values]
        first.insert(4, [60, 40])
        final = [864000, 576000]
        self.attempt(first + [[0, 576000]], "no_progress")
        self.attempt(first + [final, final, [0]], "control_failed")
        report, run = self.attempt(first + [final, final, [3456]], "verified")
        self.assertEqual(["left", "right", "total", "cost"], [c["function"] for c in report["changes"]])
        with zipfile.ZipFile(self.root / "result.zip") as z:
            for path in ("app.py", "amounts.py"):
                self.assertEqual((folder / path).read_bytes().replace(b"//", b"*"), z.read("project/" + path))

    def test_two_branches_and_merge_share_one_failure(self):
        import zipfile
        values = self.fork()
        before = project.read_snapshot(self.args[0])
        report, run = self.attempt(values + [self.complete, [1728]], "verified")
        self.assertEqual(7, report["trials"])
        self.assertEqual(10, run.call_count)
        self.assertEqual(["left", "right", "total"], [c["function"] for c in report["changes"]])
        self.assertTrue(all(c["join"] == "total" and c["witness"] == 1 for c in report["changes"]))
        self.assertEqual(before, project.read_snapshot(self.args[0]))
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertIn("ветви сходятся в total", z.read("repair.txt").decode())

    def test_fork_cannot_publish_after_veto_or_insufficient_budget(self):
        values = self.fork()
        self.attempt(values + [self.complete, [0]], "control_failed")
        with patch("repair_project.TRIALS", 6):
            self.attempt(values[:-1], "limit")

    def test_shared_source_and_all_four_positions(self):
        import compare_forks
        import compare_chains
        # Разные комбинации дают разные ответы. На контроле каждая позиция
        # должна отдельно давать нужный знак, включая исправного соседа.
        for target in ({0, 1, 2}, {0, 1, 3}, {0, 2, 3}, {1, 2, 3}, {0, 1, 2, 3}):
            factors = [2, 5, 11, 23]
            controls = []
            for i in range(4):
                xs = [0] * 4
                xs[i] = 2 if i == 0 else 1
                controls.append((xs, xs[i] if i in target else -xs[i]))
            expected = sum(x if i in target else -x for i, x in enumerate(factors))
            status, trials = compare_chains.play(compare_forks.fork(), factors, expected, controls, True, True)
            self.assertEqual("verified", status, target)
            self.assertLessEqual(trials, 16)

    def test_fork_needs_real_join_and_observations_on_same_row(self):
        import compare_forks
        import repair_project as repair
        functions, routes = compare_forks.fork()
        boards = repair.RepairBoards(routes, {0}, [0])
        moves = [((str(i), 1, i), dict(function=str(i), new="+=")) for i in range(4)]
        for move in moves:
            boards.observe(move, [1])
        boards.index_forks(functions)
        self.assertEqual("3", boards.fork_join(moves[1:], 0))
        self.assertFalse(boards.fork_moves(moves[1:3], set()))
        del routes[0]["3"]
        self.assertIsNone(boards.fork_join(moves[1:], 0))
        # Повторный вызов той же функции не образует две разные ветви.
        functions["3"][1]["sites"][-1]["name"] = "2"
        other = repair.RepairBoards(routes, {0}, [0])
        for move in moves:
            other.observe(move, [1])
        other.index_forks(functions)
        self.assertFalse(other.forks)

    def triple(self):
        self.connected()
        (self.args[0].parent / "app.py").write_text(
            "from amounts import area\ndef volume(a, b, c): return area(a, b) // c\n"
            "def cost(a, b, c, d): return volume(a, b, c) // d")
        self.args[1].write_text('[["cost",[120,2,3,4],2880],["cost",[240,3,4,2],5760],["cost",[7,1,1,1],7]]')
        self.args[2].write_text('[["cost",[144,3,2,4],3456]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        self.all_three = [2880, 5760, 7]
        # Оригинал, три одиночные пробы, пара, тройка. Первая отмена уже в кэше.
        return [[5, 10, 7], [20, 90, 7], [45, 160, 7], [80, 40, 7],
                [180, 1440, 7], self.all_three, [320, 360, 7], [720, 640, 7]]

    def test_chain_keeps_one_witness_and_reuses_prefix(self):
        import zipfile
        values = self.triple()
        before = project.read_snapshot(self.args[0])
        report, run = self.attempt(values + [self.all_three, [3456]], "verified")
        self.assertEqual((7, 1, 1, 2), tuple(report[k] for k in
                         ("trials", "pair_trials", "chain_trials", "omission_trials")))
        self.assertEqual(10, run.call_count)
        self.assertEqual([("area", 5, 1), ("volume", 5, 1), ("cost", 5, 1)],
                         [(c["function"], c["chain_trial"], c["witness"]) for c in report["changes"]])
        self.assertFalse(any("pair" in c for c in report["changes"]))
        self.assertEqual(before, project.read_snapshot(self.args[0]))
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertIn("при отмене", z.read("repair.txt").decode().lower())
            self.assertNotIn(b"//", z.read("project/app.py"))

    def test_chain_control_veto_and_no_extra_budget(self):
        values = self.triple()
        self.attempt(values + [self.all_three, [1]], "control_failed")
        with patch("repair_project.TRIALS", 6):
            report, run = self.attempt(values[:-1], "limit")
            self.assertEqual(6, report["trials"])
            self.assertEqual(7, run.call_count)

    def test_forecast_saves_the_last_omission_but_never_skips_it(self):
        import compare_chains
        for additive in (True, False):
            for n, result in [(7, "verified"), (8, "limit")]:
                fixture = compare_chains.fixture(n, additive)
                factors = [2] * n
                expected = compare_chains.value(factors, set(range(n)), additive)
                control = [([3] * n, 3 * n if additive else 9 ** n)]
                self.assertEqual((result, 16), compare_chains.play(
                    fixture, factors, expected, control, True, additive))

    def test_shorter_predictions_keep_their_turn(self):
        import compare_chains
        # Восемь одиночных проб. Если отдать ход длинной цепочке раньше
        # восьмой пары, проверка нужной пары уже не поместится в бюджет.
        for additive in (True, False):
            fixture = compare_chains.fixture(8, additive)
            factors = [10, 11, 12, 14, 15, 16, 17, 18] if additive else [2, 3, 2, 2, 2, 2, 2, 2]
            if not additive:
                factors[2] = 3
            expected = compare_chains.value(factors, {1, 2}, additive)
            old, new = [compare_chains.play(fixture, factors, expected, [], mode, additive)
                        for mode in (False, True)]
            self.assertEqual(("verified", 16), old)
            self.assertEqual(old, new)

    def test_chain_requires_same_error_on_each_omission(self):
        import repair_project
        probe = iter([({0, 1}, []), ({0}, []), ({1}, [])])
        self.assertFalse(repair_project.RepairBoards.necessary((1, 2, 3), {0, 1}, lambda _: next(probe)))
        values = self.triple()
        # Неизменившийся ответ пары не даёт хода тройке.
        report, run = self.attempt(values[:4] + [values[0]] * 3, "no_progress")
        self.assertEqual(6, report["trials"])
        self.assertEqual(7, run.call_count)

    def pair_fixture(self):
        import repair_project
        self.connected()
        (self.root / ".stand").mkdir()
        (self.args[0].parent / "app.py").write_text(
            "from amounts import area\ndef volume(a, b, c): return area(a, b) - c")
        self.args[1].write_text('[["volume",[12,3,2],38],["volume",[24,4,3],99]]')
        self.args[2].write_text('[["volume",[11,2,3],25]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        self.history = self.root / ".stand" / repair_project.PairHistory.FILE
        self.singles = [[2, 3], [34, 93], [6, 9], [8, 18]]
        self.success = [[38, 99], [38, 99], [25]]
        self.cold = self.singles + self.success
        self.warm = self.singles[:3] + self.success

    def product_case(self, language="python"):
        (self.root / ".stand").mkdir(exist_ok=True)
        self.args = (self.sample / language / "project.json", *self.args[1:])
        self.src = next(self.args[0].parent.glob("*mounts.*"))
        self.args[1].write_text('[["subtotal",[3,2],6],["subtotal",[4,2],8]]')
        self.args[2].write_text('[["subtotal",[5,3],15]]')
        self.normal = [[1, 2], [5, 6], [6, 8], [6, 8], [15]]
        self.fast = [self.normal[0], *self.normal[2:]]
        self.options["confirm"] = self.repair(*self.args)["plan"]
        report, _ = self.attempt(self.normal, "verified", out=self.sample)
        self.assertEqual(2, report["trials"])

    def test_cloud_priority_claim_is_exclusive_and_respects_revocation(self):
        import function_history
        import repair_project
        self.product_case()
        name, _, sources, rev, public, _, _ = repair_project.read(*self.args)
        functions, routes = repair_project.analyze("python", sources, public)
        def reader():
            return function_history.History(self.root, self.args[0], rev, "python", functions,
                                            project_name=name, sources=sources, routes=routes,
                                            public=public, baseline=self.normal[0])
        a, b = reader(), reader()
        first, second = a.offer(), b.offer()
        def revoked():
            raise repair_project.Stop("revoked")
        with self.assertRaises(repair_project.Stop):
            a.claim(first, revoked)
        self.assertEqual([], list((self.root / ".stand").glob(".*")))
        self.assertTrue(a.claim(first, lambda: None))
        self.assertFalse(b.claim(second, lambda: None))
        self.assertEqual("spent", b.decision)

    def test_cloud_priority_legacy_entries_readable_but_silent(self):
        import function_history
        self.product_case()
        journal = self.root / ".stand" / function_history.FILE
        journal.write_text(json.dumps([row[:5] for row in json.loads(journal.read_text())]))
        preview = self.repair(*self.args, stand=self.root)
        self.assertEqual("found", preview["function_history"]["status"])
        r, _ = self.attempt(self.normal, "verified")
        self.assertEqual(("no_match", 2), (r["cloud_priority"], r["trials"]))

    def test_cloud_priority_across_revisions_and_cold_turn_after_hit(self):
        import zipfile
        self.product_case()
        self.src.write_text("\n\n" + self.src.read_text())
        (self.src.parent / "limits.py").write_text("def qualifies(a,b): return a == b")
        self.attempt([], "stale")
        plan = self.repair(*self.args, stand=self.root)
        memory = plan["function_history"]
        self.assertEqual([], memory["entries"])
        self.assertEqual(["A"], [x["board"] for x in memory["prior_revisions"]])
        self.options["confirm"] = plan["plan"]
        r, run = self.attempt(self.fast, "verified")
        self.assertIn("return a * b", run.call_args_list[1].args[2]["program"]["amounts.py"])
        self.assertEqual(("single", 1, "cloud_a"), (r["cloud_priority"], r["trials"], r["relays"][0]["reason"]))
        self.assertEqual([2, 2, 2, 1], [len(c.args[2]["tests"]) for c in run.call_args_list])
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertEqual(r, json.loads(z.read("receipt.json")))
        (self.root / "result.zip").unlink()
        normal, _ = self.attempt(self.normal, "verified")
        self.assertEqual(("spent", 2, []), (normal["cloud_priority"], normal["trials"], normal["relays"]))

    def test_cloud_priority_miss_no_repeat_and_no_second_vote(self):
        self.product_case()
        r, run = self.attempt([[1, 2], [0, 0], [5, 6]], "no_progress")
        self.assertEqual(2, r["trials"])
        self.assertEqual(3, run.call_count)
        self.assertEqual([dict(reason="cloud_a", trial=1, examples=2, matched=False)], r["relays"])
        self.assertIn("a * b", run.call_args_list[1].args[2]["program"]["amounts.py"])
        self.assertIn("a + b", run.call_args_list[2].args[2]["program"]["amounts.py"])
        cold, _ = self.attempt(self.normal, "verified")
        self.assertEqual(("spent", 2), (cold["cloud_priority"], cold["trials"]))

    def test_cloud_priority_never_overrules_fresh_facts_or_cost(self):
        self.product_case()
        for option in (dict(high_cost=True), dict(urgent=True)):
            plan = self.repair(*self.args, **option)["plan"]
            r, _ = self.attempt(self.normal, "verified", confirm=plan, **option)
            self.assertEqual((2, []), (r["trials"], r["relays"]))
            (self.root / "result.zip").unlink()
        changed = [[0, 1], *self.normal[1:]]
        _, run = self.attempt(changed[:2] + [dict(status="blocked")], "blocked")
        self.assertIn("return a + b", run.call_args_list[1].args[2]["program"]["amounts.py"])
        # Другая реализация той же функции и неизменные ответы.
        self.src.write_text(self.src.read_text().replace("a - b", "b - a"))
        plan = self.repair(*self.args)["plan"]
        r, _ = self.attempt(self.normal, "verified", confirm=plan)
        self.assertEqual(("no_match", []), (r["cloud_priority"], r["relays"]))

    def test_cloud_priority_control_refusal_and_interruption(self):
        self.product_case()
        self.attempt([self.normal[0], dict(status="blocked")], "blocked")
        r, _ = self.attempt(self.normal, "verified")
        self.assertEqual("spent", r["cloud_priority"])
        (self.root / "result.zip").unlink()
        r, _ = self.attempt(self.fast[:-1] + [[2]], "control_failed")
        self.assertEqual("single", r["cloud_priority"])
        cold, _ = self.attempt(self.normal, "verified")
        self.assertEqual(("conflict", 2), (cold["cloud_priority"], cold["trials"]))

    def test_cloud_priority_both_fresh_signals_before_board_b(self):
        self.pair_fixture()
        src = self.args[0].parent / "app.py"
        src.write_text("from amounts import area\ndef identity(x): return x\n"
                       "def volume(a, b, c): return area(a, b) - identity(c)")
        self.args[1].write_text('[["volume",[12,3,2],38],["volume",[24,4,3],99],["volume",[7,1,0],7]]')
        cold = [[2, 3, 7], [34, 93, 7], [6, 9, 7], [8, 18, 0], [38, 99, 7], [38, 99, 7], [25]]
        self.attempt(cold, "verified", out=self.sample, confirm=self.repair(*self.args)["plan"])
        # Из-за второго вызова нет переноса пары по форме. Сдвиг строк
        # отменяет и точное совпадение в старом журнале пар.
        past = self.history.read_bytes()
        src.write_text("\n" + src.read_text())
        self.options["confirm"] = self.repair(*self.args)["plan"]
        r, _ = self.attempt([cold[0], [34, 3, 7], [2, 9, 7], cold[0]], "no_progress")
        self.assertEqual([], r.get("relays", []))
        r, run = self.attempt(cold[:3] + cold[4:], "verified")
        self.assertEqual(("pair", 3, 1), (r["cloud_priority"], r["trials"], r["pair_trials"]))
        self.assertEqual([dict(reason="cloud_b", trial=3, examples=2, matched=True)], r["relays"])
        self.assertEqual(6, run.call_count)
        self.assertEqual(past, self.history.read_bytes())
        (self.root / "result.zip").unlink()
        normal, _ = self.attempt(cold, "verified")
        self.assertEqual(("spent", 4), (normal["cloud_priority"], normal["trials"]))

    def test_cloud_priority_kotlin_and_changed_examples(self):
        self.product_case("kotlin")
        self.args[1].write_text('[["subtotal",[3,2],6],["subtotal",[5,3],15]]')
        changed = [[1, 2], [5, 8], [6, 15], [6, 15], [18]]
        self.args[2].write_text('[["subtotal",[6,3],18]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        r, _ = self.attempt(changed, "verified")
        self.assertEqual(("no_match", 2), (r["cloud_priority"], r["trials"]))
        (self.root / "result.zip").unlink()
        self.src.write_text("\n" + self.src.read_text())
        r, _ = self.attempt(changed[:1] + changed[2:], "verified", confirm=self.repair(*self.args)["plan"])
        self.assertEqual(("single", 1), (r["cloud_priority"], r["trials"]))

    def test_cloud_priority_does_not_promote_sequential_repairs_to_pair(self):
        (self.root / ".stand").mkdir()
        steps = [self.original, self.partial, self.correct, self.correct, [13, 0, 8]]
        self.attempt(steps, "verified", out=self.sample)
        r, _ = self.attempt(steps, "verified")
        self.assertEqual(("no_match", []), (r["cloud_priority"], r["relays"]))

    def test_function_history_is_local_to_declaration_and_shared_trial(self):
        import function_history
        self.pair_fixture()
        def memory(name, path=None):
            return project.zoom(path or self.args[0], name, cloud=True, stand=self.root)["history"]
        self.assertEqual("empty", memory("area")["status"])
        self.attempt(self.cold, "verified")
        area = memory("area")["entries"]
        volume = memory("volume")["entries"]
        self.assertEqual("verified", area[0]["outcome"])
        self.assertEqual(2, area[0]["edits"])
        self.assertEqual("// -> *", area[0]["places"][0]["action"])
        self.assertEqual(area[0]["trial"], volume[0]["trial"])
        self.assertNotEqual(area[0]["places"], volume[0]["places"])
        self.assertIn("no_progress", {e["outcome"] for e in area[1:]})
        self.assertEqual("empty", memory("qualifies")["status"])
        with patch("mixed.checked_boundary", side_effect=AssertionError):
            preview = self.repair(*self.args, stand=self.root)
        self.assertEqual(self.options["confirm"], preview["plan"])
        entry = preview["function_history"]["entries"][0]
        self.assertTrue(entry["same_examples"])
        old = self.args[1].read_bytes()
        self.args[1].write_text('[["volume",[12,3,2],40]]')
        revised = self.repair(*self.args, stand=self.root)
        self.assertFalse(revised["function_history"]["entries"][0]["same_examples"])
        self.args[1].write_bytes(old)
        self.assertEqual({"area", "volume"}, {x["function"] for x in entry["places"]})
        file = self.root / ".stand" / function_history.FILE
        for word in ("area", "volume", ".py", "11, 2, 3", "12, 3, 2", "amounts", "return", "sample"):
            self.assertNotIn(word, file.read_text())
        (self.root / "result.zip").unlink()
        self.attempt(self.warm, "verified")
        self.assertEqual(1, sum(e["outcome"] == "verified" for e in memory("area")["entries"]))
        clone = self.root / "clone"
        shutil.copytree(self.args[0].parent, clone)
        self.assertEqual("empty", memory("area", clone / "project.json")["status"])
        (self.args[0].parent / "app.py").write_text("def volume(): return 0")
        self.assertEqual("empty", memory("area")["status"])

    def test_function_history_identifies_the_regression_and_ignores_interrupted_work(self):
        import function_history
        (self.root / ".stand").mkdir()
        wrong = self.original.copy()
        wrong[2] = 9
        with patch("repair_project.TRIALS", 1):
            self.attempt([self.original, wrong], "limit")
        preview = self.repair(*self.args, stand=self.root)
        self.assertEqual(["regression"], [e["outcome"] for e in preview["function_history"]["entries"]])
        file = self.root / ".stand" / function_history.FILE
        before = file.read_bytes()
        self.attempt([self.original, self.partial, dict(status="blocked")], "blocked")
        self.assertEqual(before, file.read_bytes())

    def test_function_history_keeps_refutation_without_granting_success(self):
        import function_history
        self.pair_fixture()
        self.attempt(self.cold[:-1] + [[0]], "control_failed")
        def memory():
            return project.zoom(self.args[0], "area", cloud=True, stand=self.root)["history"]
        rows = memory()["entries"]
        self.assertEqual("control_failed", rows[0]["outcome"])
        self.assertFalse(any(row["outcome"] == "verified" for row in rows))
        self.attempt(self.cold, "verified")
        rows = memory()["entries"]
        self.assertEqual({"verified", "control_failed"},
                         {row["outcome"] for row in rows if row["trial"] == rows[0]["trial"]})
        file = self.root / ".stand" / function_history.FILE
        file.write_text('[[1]]')
        self.assertEqual("unavailable", memory()["status"])
        (self.root / "result.zip").unlink()
        self.attempt(self.warm, "verified")
        self.assertEqual('[[1]]', file.read_text())

    def test_function_history_requires_issue_and_unchanged_access(self):
        import function_history
        self.pair_fixture()
        file = self.root / ".stand" / function_history.FILE
        with patch("mixed.checked_boundary", return_value=None):
            self.assertEqual("blocked", self.repair(*self.args, **self.options)["status"])
        self.assertFalse(file.exists())
        with patch("run_order.publish", side_effect=FileExistsError):
            self.attempt(self.cold, "exists")
        self.assertFalse(file.exists())
        allowed = lambda: not (self.root / "result.zip").exists()
        self.attempt(self.cold, "verified", allowed=allowed)
        self.assertFalse(file.exists())
        self.assertEqual([], list((self.root / ".stand").glob(".*")))
        file.symlink_to(self.args[1])
        view = project.zoom(self.args[0], "volume", cloud=True, stand=self.root)
        self.assertEqual("unavailable", view["history"]["status"])

    def test_alternative_needs_matching_plan_and_only_open_evidence(self):
        import zipfile
        self.pair_fixture()
        self.args[1].write_text(json.dumps([["volume", [12, 3, 12], 48], ["volume", [6, 2, 6], 18],
                                            ["volume", [20, 4, 2], 82]]))
        plan = self.repair(*self.args)["plan"]
        self.attempt([], "stale", confirm=plan, self_correct=False)
        with self.assertRaises(ValueError):
            self.repair(*self.args, self_correct=1)
        singles = [[-8, -3, 3], [24, 6, 78], [16, 9, 7]]
        answer = [48, 18, 82]
        wrong = singles + [answer, answer, [0]]
        report, run = self.attempt(wrong, "control_failed", confirm=plan)
        self.assertEqual(run.call_count, 6)
        self.assertEqual(report["corrections"], [dict(reason="keep_pair", witness=3)])
        self.assertEqual(report["relays"][0]["reason"], "alternative")
        for call in run.call_args_list[:-1]:
            self.assertEqual(len(call.args[2]["tests"]), 3)
        self.assertEqual(run.call_args_list[-1].args[2]["tests"], [["volume", [11, 2, 3]]])
        report, _ = self.attempt(singles + [answer, answer, [25]], "verified", confirm=plan)
        self.assertEqual(report["trials"], 3)
        with zipfile.ZipFile(self.root / "result.zip") as archive:
            self.assertIn("пример № 3", archive.read("repair.txt").decode())

    def evidence_fixture(self, files):
        self.pair_fixture()
        self.args[1].write_text('[["volume",[12,3,12],48],["volume",[6,2,6],18]]')
        self.parent = self.args[0].parent
        for path, text in files.items():
            (self.parent / path).write_text(text)
        self.options["evidence"] = list(files)
        self.options["confirm"] = self.repair(*self.args, evidence=list(files))["plan"]
        self.draw = [[-8, -3], [24, 6], [16, 9], [48, 18], [48, 18]]

    def dialogue_fixture(self, files=None):
        self.evidence_fixture(files or {})
        self.events = []
        def clarify(frame):
            self.events.append(frame)
            return dict(request=frame["request"], answer=49)
        def approve(frame):
            self.events.append(frame)
            return dict(request=frame["request"], confirm=frame["plan"])
        self.plain = self.options["confirm"]
        self.options.update(clarify=clarify, approve=approve)
        self.options["confirm"] = self.repair(*self.args, evidence=self.options["evidence"],
                                              clarify=clarify, approve=approve)["plan"]
        self.assertNotEqual(self.plain, self.options["confirm"])
        self.assertEqual(self.events, [])

    def test_dialogue_continues_same_fork_without_new_search(self):
        import zipfile
        self.dialogue_fixture()
        self.attempt([], "stale", confirm=self.plain)
        report, run = self.attempt(self.draw + [[52], [49], [48, 18, 49], [25]], "verified")
        self.assertEqual((report["before_answer"], report["evidence_trials"], report["trials"]), (4, 2, 6))
        self.assertEqual(run.call_count, 9)
        question, approval = self.events
        self.assertEqual(set(question), {"request", "question", "status", "trials"})
        self.assertEqual(set(question["question"]), {"inputs", "function", "reason", "text"})
        self.assertEqual(question["question"]["inputs"], [12, 3, 13])
        self.assertEqual(approval["request"], question["request"])
        self.assertNotEqual(approval["plan"], self.options["confirm"])
        self.assertEqual(approval["example"], ["volume", [12, 3, 13], 49])
        self.assertEqual(approval["extra_trials"], 2)
        with zipfile.ZipFile(self.root / "result.zip") as archive:
            self.assertEqual(json.loads(archive.read("tests.json"))[-1], approval["example"])
            self.assertNotIn(question["request"].encode(), archive.read("receipt.json"))
        self.assertEqual(len(json.loads(self.args[1].read_text())), 2)

    def test_dialogue_after_neutral_document_preserves_both_versions(self):
        import zipfile
        self.dialogue_fixture({"notes.txt": "volume(0,1,0) = 0"})
        values = self.draw + [[0], [0], [52], [49], [48,18,0,49]]
        failed, calls = self.attempt(values + [[0]], "control_failed")
        self.assertEqual(calls.call_count, 11)
        self.assertEqual(failed["before_answer"], 6)
        self.events.clear()
        report, run = self.attempt(values + [[25]], "verified")
        self.assertEqual((report["before_answer"], report["evidence_trials"], report["trials"]), (6,4,8))
        review, = report["corrections"]
        self.assertEqual((review["selected"], review["number"], review["examples"]), ("pair",4,2))
        question, approval = self.events
        self.assertEqual(question["question"]["reason"], "tie")
        self.assertEqual(question["question"]["inputs"], [12,3,13])
        self.assertNotIn("predicted", str(question))
        self.assertEqual((approval["trials"], approval["extra_trials"]), (6,2))
        self.assertEqual([len(c.args[2]["tests"]) for c in run.call_args_list], [2]*5+[1]*4+[4,1])
        for i in (0,1):
            self.assertEqual(run.call_args_list[5+i].args[2]["program"], run.call_args_list[7+i].args[2]["program"])
        self.assertEqual(run.call_args.args[2]["tests"], [["volume",[11,2,3]]])
        with zipfile.ZipFile(self.root / "result.zip") as archive:
            tests = json.loads(archive.read("tests.json"))
            self.assertEqual(tests[-2:], [["volume",[0,1,0],0], approval["example"]])
        self.assertEqual((self.parent / "notes.txt").read_text(), "volume(0,1,0) = 0")

    def test_neutral_document_never_prompts_twice_or_exceeds_budget(self):
        self.dialogue_fixture({"notes.txt": "volume(0,1,0) = 0"})
        values = self.draw + [[0],[0]]
        with patch("repair_project.TRIALS", 7):
            self.attempt(values, "limit")
        self.assertFalse(self.events)
        self.attempt(values, "cancelled", clarify=lambda _:None)
        for actual, reason in (([49,49], "tie"), ([51,52], "neither")):
            self.events.clear()
            result, run = self.attempt(values + [[n] for n in actual], "needs_example")
            self.assertEqual(result["agent_question"]["reason"], reason)
            self.assertEqual(len(self.events), 2)
            self.assertEqual(run.call_count, 9)
        def change(frame):
            (self.parent / "notes.txt").write_text("volume(0,1,0) = 1")
            return dict(request=frame["request"], confirm=frame["plan"])
        self.attempt(values, "stale", approve=change)

    def test_document_uses_all_remaining_slots_before_question(self):
        self.dialogue_fixture({"notes.txt": "\n".join(f"volume(0,{i},0) = 0" for i in range(1,63))})
        self.attempt(self.draw + [[0]*62, [0]*62], "example_limit")
        self.assertFalse(self.events)

    def test_document_already_covers_question_or_decides_alone(self):
        self.dialogue_fixture({"notes.txt": "volume(12,3,13) = 49"})
        result, run = self.attempt(self.draw + [[49],[49]], "needs_example")
        self.assertIsNone(result["agent_question"]["inputs"])
        self.assertEqual(run.call_count, 7)
        self.attempt(self.draw + [[52], [49], [48,18,49], [25]], "verified")
        self.assertFalse(self.events)

    def test_dialogue_rejects_replay_and_wrong_confirmation(self):
        self.dialogue_fixture()
        self.attempt(self.draw, "unconfirmed", approve=lambda f: dict(request=f["request"], confirm=self.plain))
        old = self.events[0]["request"]
        for reply in (lambda f: dict(request=old, answer=49), lambda f: dict(request=f["request"], answer=True),
                      lambda f: dict(request=f["request"], answer=2**31),
                      lambda f: dict(request=f["request"], answer=49, inputs=[1, 2, 3])):
            _, run = self.attempt(self.draw, "invalid_reply", clarify=reply)
            self.assertEqual(run.call_count, 5)
        self.attempt(self.draw, "cancelled", clarify=lambda f: None)
        self.attempt(self.draw, "cancelled", approve=lambda f: None)
        self.assertNotEqual(old, self.events[-1]["request"])

    def test_dialogue_rechecks_permission_and_plan_after_pause(self):
        self.dialogue_fixture({"extra.txt": "Пока нет примера"})
        allowed = [True]
        def revoke(frame):
            allowed[0] = False
            return dict(request=frame["request"], answer=49)
        self.attempt(self.draw, "revoked", allowed=lambda: allowed[0], clarify=revoke)
        self.assertFalse(self.events)
        def change(frame):
            (self.parent / "extra.txt").write_text("volume(12, 3, 13) = 52")
            return dict(request=frame["request"], confirm=frame["plan"])
        _, run = self.attempt(self.draw, "stale", approve=change)
        self.assertEqual(run.call_count, 5)

    def test_dialogue_cannot_override_conflict(self):
        self.dialogue_fixture({"notes.txt": "volume(12,3,13) = 49\nvolume(12,3,13) = 52"})
        conflict, _ = self.attempt(self.draw, "needs_example")
        self.assertEqual(conflict["agent_question"]["reason"], "conflict")
        self.assertFalse(self.events)

    def test_dialogue_cannot_choose_when_neither_passes(self):
        self.dialogue_fixture()
        report, run = self.attempt(self.draw + [[50], [52]], "needs_example")
        self.assertEqual(report["agent_question"]["reason"], "neither")
        self.assertEqual(run.call_count, 7)
        self.assertEqual(len(self.events), 2)

    def test_dialogue_blocks_closed_input_and_checks_budget_first(self):
        self.dialogue_fixture()
        with patch("repair_project.TRIALS", 5):
            self.attempt(self.draw, "limit")
        self.assertFalse(self.events)
        self.args[2].write_text('[["volume",[12,3,13],11]]')
        plan = self.repair(*self.args, clarify=self.options["clarify"], approve=self.options["approve"])["plan"]
        report, run = self.attempt(self.draw, "new_order_required", confirm=plan)
        self.assertEqual(run.call_count, 5)
        self.assertNotIn("agent_question", report)
        self.assertEqual(len(self.events), 1)

    def test_dialogue_cli_requires_one_bounded_json_object(self):
        import io
        import repair_project
        with patch("sys.stdin") as channel, patch("sys.stdout", new_callable=io.StringIO):
            for raw in (b'{"answer":1,"answer":2}\n', b'{}', b'[]\n', b' '*4096 + b'{}\n', b'not-json\n'):
                channel.buffer = io.BytesIO(raw)
                self.assertEqual(repair_project.exchange({}), {})
            channel.buffer = io.BytesIO(b'{"answer":-7}\n')
            self.assertEqual(repair_project.exchange({}), {"answer": -7})
            self.assertIsNone(repair_project.exchange({}))

    def test_unknown_roles_keep_both_versions_without_inventing_a_question(self):
        self.dialogue_fixture()
        src = self.parent / "app.py"
        for depth in (2, 8):
            lines = ["from amounts import area", "def volume(a,b,c):", "    v0 = area(a,b)"]
            lines.extend(f"    v{i} = v{i-1}" for i in range(1, depth))
            src.write_text("\n".join(lines + [f"    return v{depth-1} - c"]))
            plan = self.repair(*self.args, clarify=self.options["clarify"], approve=self.options["approve"])
            report, run = self.attempt(self.draw, "needs_example", confirm=plan["plan"])
            review, = report["corrections"]
            self.assertEqual((review["roles"], review["remaining"], review["trials"]), (None, 2, [3,4]))
            self.assertIsNone(report["agent_question"]["inputs"])
            self.assertEqual(run.call_count, 5)
            self.assertEqual(self.events, [])
            self.assertFalse(self.history.exists())
            # Один прогноз ничью не доказывает.
            r, _ = self.attempt(self.draw[:-1] + [[0,18], [48,18], [25]], "verified",
                                confirm=plan["plan"])
            self.assertNotIn("agent_question", r)
            (self.root / "result.zip").unlink()

    def test_dependency_can_resolve_a_tie_without_argument_roles(self):
        self.evidence_fixture({"manual.md": "area(12, 3) → 36", "test.py": "assert area(12,3) == 36"})
        src = self.parent / "app.py"
        src.write_text("from amounts import area\ndef volume(a,b,c):\n    x = area(a,b)\n    y = x\n    return y - c")
        plan = self.repair(*self.args, evidence=self.options["evidence"])
        report, run = self.attempt(self.draw + [[4], [36], [48,18,36], [25]], "verified", confirm=plan["plan"])
        review, = report["corrections"]
        self.assertIsNone(review["roles"])
        self.assertEqual((review["remaining"], review["selected"], review["function"]), (1, "pair", "area"))
        self.assertEqual((report["trials"], report["evidence_trials"]), (6, 2))
        for call in run.call_args_list[5:7]:
            self.assertEqual(call.args[2]["tests"], [["area", [12,3]]])
        self.assertEqual(run.call_args.args[2]["tests"], [["volume",[11,2,3]]])
        self.assertFalse(self.history.exists())

    def test_dependency_can_refute_both_without_control_or_learning(self):
        self.evidence_fixture({"req.json": '[["area",[12,3],7]]'})
        report, run = self.attempt(self.draw + [[4],[36]], "needs_example")
        self.assertEqual(report["corrections"][0]["remaining"], 0)
        q = report["agent_question"]
        self.assertEqual((q["function"], q["inputs"], q["reason"]), ("area", [12,3], "neither"))
        self.assertEqual(run.call_count, 7)
        self.assertFalse(self.history.exists())
        self.args[2].write_text('[["area",[12,3],36]]')
        with self.assertRaisesRegex(ValueError, "контролем"):
            self.repair(*self.args, evidence=self.options["evidence"])

    def test_conflicting_dependency_examples_ask_about_the_dependency(self):
        self.evidence_fixture({"rule.txt":"area(12,3) = 4", "test.py":"assert area(12,3) == 36"})
        report, run = self.attempt(self.draw, "needs_example")
        q = report["agent_question"]
        self.assertEqual((q["reason"], q["function"], q["inputs"]), ("conflict", "area", [12,3]))
        self.assertEqual(run.call_count, 5)

    def test_dependency_and_caller_must_agree_on_one_version(self):
        self.evidence_fixture({"rule.txt":"area(12,3) = 4\nvolume(12,3,13) = 49"})
        report, _ = self.attempt(self.draw + [[52,4], [49,36]], "needs_example")
        self.assertEqual(report["corrections"][0]["remaining"], 0)
        self.assertEqual(report["agent_question"]["reason"], "neither")
        self.assertIsNone(report["agent_question"]["inputs"])

    def test_literal_test_and_document_choose_pair_without_restarting(self):
        import zipfile
        self.evidence_fixture({"manual.md": "Расчёт\n`volume(12, 3, 13) → 49`",
                               "tests.py": "raise Exception('never run')\ndef test_price():\n    assert volume(20,4,2) == 82"})
        ask = Mock()
        report, run = self.attempt(self.draw + [[52, 10], [49, 82], [48, 18, 49, 82], [25]],
                                   "verified", on_question=ask)
        ask.assert_not_called()
        self.assertEqual((report["trials"], report["evidence_trials"], report["tests"]), (6, 2, 4))
        self.assertEqual(report["corrections"][0]["selected"], "pair")
        self.assertEqual(len(report["changes"]), 2)
        self.assertFalse(self.history.exists())
        self.assertEqual(len(run.call_args_list), 9)
        for call in run.call_args_list:
            payload = call.args[2]
            self.assertEqual(set(payload["program"]), set(json.loads(self.args[0].read_text())["files"]))
            self.assertTrue(all(len(item) == 2 for item in payload["tests"]))
        self.assertEqual(run.call_args_list[-1].args[2]["tests"], [["volume", [11, 2, 3]]])
        with zipfile.ZipFile(self.root / "result.zip") as archive:
            self.assertIn("manual.md", archive.read("repair.txt").decode())
            self.assertEqual(json.loads(archive.read("tests.json"))[-1], ["volume", [20, 4, 2], 82])
            self.assertNotIn(b"never run", archive.read("receipt.json"))

    def test_other_input_selects_single_and_control_remains_a_veto(self):
        self.evidence_fixture({"spec.json": '{"examples":[["volume",[20,4,2],10]]}'})
        extra = self.draw + [[10], [82], [48, 18, 10]]
        failed, calls = self.attempt(extra + [[15]], "control_failed")
        self.assertEqual(failed["corrections"][0]["selected"], "single")
        self.assertEqual(calls.call_count, 9)
        self.assertFalse(self.history.exists())
        failed, _ = self.attempt(extra[:-1] + [[48, 18, 99]], "unstable")
        self.assertNotIn("agent_question", failed)

    def test_known_pair_does_not_replace_current_evidence(self):
        import repair_project
        self.evidence_fixture({"manual.txt": "volume(12, 3, 13) = 52"})
        with patch.object(repair_project.PairHistory, "load", return_value={"a"*64: None}), \
                patch.object(repair_project.PairHistory, "prefer", return_value=True) as prefer:
            report, _ = self.attempt(self.draw + [[52], [49], [48, 18, 52], [25]], "verified")
            self.assertEqual(report["corrections"][0]["selected"], "single")
            prefer.assert_not_called()

    def test_answer_on_both_boards_and_unrelated_evidence_stay_silent(self):
        self.evidence_fixture({"notes.txt": "volume(12,3,13) = 49"})
        self.args[1].write_text('[["volume",[12,3,2],38],["volume",[24,4,3],99]]')
        plan = self.repair(*self.args, evidence=self.options["evidence"])
        ask = Mock()
        report, run = self.attempt(self.cold, "verified", confirm=plan["plan"], on_question=ask)
        ask.assert_not_called()
        self.assertEqual(report["evidence_trials"], 0)
        self.assertEqual(run.call_count, len(self.cold))

    def test_conflict_asks_once_without_choosing_by_majority(self):
        self.evidence_fixture({"spec.json": '[["volume",[20,4,2],10]]',
                               "doc.txt": "volume(20,4,2) = 82\nvolume(20,4,2) = 82"})
        ask = Mock()
        report, calls = self.attempt(self.draw, "needs_example", on_question=ask)
        ask.assert_called_once_with(report["agent_question"])
        message = report["agent_question"]
        self.assertEqual((message["reason"], message["inputs"]), ("conflict", [20, 4, 2]))
        self.assertNotIn("predicted", str(message))
        self.assertEqual(calls.call_count, 5)
        self.assertEqual(report["evidence_trials"], 0)

    def test_extra_evidence_cannot_force_a_winner(self):
        self.evidence_fixture({"doc.txt": "volume(12, 3, 13) -> 50"})
        for values, reason in (([[52], [49]], "neither"), ([[50], [50]], "tie")):
            r, calls = self.attempt(self.draw + values, "needs_example")
            self.assertEqual(r["agent_question"]["reason"], reason)
            self.assertIsNone(r["agent_question"]["inputs"])
            self.assertEqual(r["corrections"][0]["remaining"], 2 if reason == "tie" else 0)
            self.assertEqual(calls.call_count, 7)
        self.attempt(self.draw + [dict(status="failed")], "failed")
        with patch("repair_project.TRIALS", 5):
            self.attempt(self.draw, "limit")

    def test_changed_source_before_and_during_execution(self):
        self.evidence_fixture({"doc.md": "volume(12,3,13) = 49"})
        source = self.parent / "doc.md"
        self.attempt([], "stale", evidence=[])
        source.write_text("volume(12,3,13) = 52")
        self.attempt([], "stale")
        source.write_text("volume(12,3,13) = 49")
        answers = iter(self.draw)
        def change(*args):
            source.unlink()
            return next(answers)
        ask = Mock()
        _, calls = self.attempt(change, "stale", on_question=ask)
        self.assertEqual(calls.call_count, 1)
        ask.assert_not_called()

    def test_closed_input_and_paths_cannot_supply_an_answer(self):
        self.evidence_fixture({})
        (self.parent / "copy.json").write_text('[["volume",[11,2,3],999]]')
        (self.parent / "link.json").symlink_to(self.args[2])
        for path in ("../tests.json", "app.py", "project.json", "link.json", "copy.json", str(self.args[2])):
            with self.subTest(path=path), self.assertRaises((ValueError, OSError)):
                self.repair(*self.args, evidence=[path])

    def test_unreachable_assert_and_callback_cannot_change_report(self):
        self.evidence_fixture({"tests.py": "def test_skip():\n    return\n    assert volume(12,3,13) == 49"})
        report, _ = self.attempt(self.draw, "needs_example", on_question=lambda q: q["inputs"].clear())
        self.assertEqual(report["agent_question"]["inputs"], [12, 3, 13])

    def test_no_guess_from_comments_unrelated_or_computed_tests(self):
        self.evidence_fixture({"tests.py": """# assert volume(12,3,13) == 49
'assert volume(12,3,13) == 49'
assert volume(12,3,13) == guess()
assert volume(12,3,13) == True
assert another(12,3,13) == 52
if False:
    assert volume(12,3,13) == 49
""", "manual.md": "Не следует писать volume(12,3,13) = 49"})
        r, _ = self.attempt(self.draw, "needs_example")
        self.assertEqual(r["agent_question"]["reason"], "missing")
        self.assertEqual(r["agent_question"]["inputs"], [12, 3, 13])

    def test_coordinates_for_all_orders_and_shared_inputs(self):
        from itertools import permutations
        import self_correction as sc
        names = "abc"
        files = {}
        for i, order in enumerate(permutations(range(3))):
            x, y, z = (names[k] for k in order)
            files[f"Box{i}.kt"] = (
                f"fun volume(a: Int,b: Int,c: Int): Int = (area({x}, {y})) - ({z})").encode()
        files["Shared.kt"] = b"fun volume(a: Int,b: Int,c: Int): Int = area(a,c) - c"
        files["Named.kt"] = b"fun volume(a: Int,b: Int,c: Int): Int = area(x=a,y=c) - b"
        files["Reverse.kt"] = b"fun volume(a: Int,b: Int,c: Int): Int = b - area(a,c)"
        graph = project.inspect_language("kotlin", files, trace="--graph")
        detail = project.inspect_language("kotlin", files, trace="--repair")
        def roles(path):
            sites = detail[path]["functions"][0]["sites"]
            return next(s for s in sites if s["kind"] == "edit").get("roles")
        for i, order in enumerate(permutations(range(3))):
            path = f"Box{i}.kt"
            self.assertEqual(graph[path], graph["Box0.kt"])
            self.assertEqual(roles(path), list(order))
            x, y, z = (names[k] for k in order)
            py = f"def volume(a,b,c): return area({x},{y}) - {z}".encode()
            self.assertEqual(sc.python_roles(py, "volume", "area"), list(order))
            def place(values):
                return [values[order.index(j)] for j in range(3)]
            public = [["volume", place([4,2,8]), 16], ["volume", place([6,3,18]), 36]]
            q = sc.question(public, [-6,-16], "volume", roles(path))
            self.assertEqual(q["inputs"], place([4,2,9]))
            self.assertEqual((q["predicted_single"], q["predicted_pair"]), (18, 17))
        self.assertEqual(roles("Shared.kt"), [0,2,2])
        self.assertIsNone(sc.question([["volume", [6, 9, 2], 16]], [6], "volume", roles("Shared.kt")))
        self.assertIsNone(roles("Named.kt"))
        self.assertIsNone(roles("Reverse.kt"))
        for raw in ("1:edit:4:-:args:03", "1:edit:4:-:args:103", "1:edit:4:+:args:201"):
            with self.assertRaises(ValueError):
                project.parse_sites(raw)

    def test_named_arguments_follow_the_target_across_files(self):
        import self_correction as sc
        files = {
            "Area.kt": b"fun area(x: Int,y: Int): Int = x / y",
            "Box.kt": b"fun volume(a: Int,b: Int,c: Int): Int = area(y=c, x=a) - b",
            "Same.kt": b"fun volume(a: Int,b: Int,c: Int): Int = area(y=c, x=a) - c",
            "Mixed.kt": b"fun volume(a: Int,b: Int,c: Int): Int = area(a, y=c) - b",
        }
        report = project.inspect_language("kotlin", files, trace="--repair")
        def edit(path):
            return next(s for s in report[path]["functions"][0]["sites"] if s["kind"] == "edit")
        target = report["Area.kt"]["functions"][0]
        self.assertEqual(target["parameter_names"], ["x","y"])
        self.assertEqual(set(edit("Area.kt")), {"kind","op","line","column"})
        self.assertEqual(edit("Box.kt")["written"], [2,0,1])
        self.assertEqual(sc.kotlin_roles(edit("Box.kt"), target), [0,2,1])
        self.assertEqual(sc.kotlin_roles(edit("Same.kt"), target), [0,2,2])
        self.assertEqual(sc.kotlin_roles(edit("Box.kt"), {"parameter_names":["y","x"]}), [2,0,1])
        self.assertIsNone(sc.kotlin_roles(edit("Box.kt"), {"parameter_names":["v","w"]}))
        self.assertIsNone(sc.kotlin_roles(edit("Mixed.kt"), target))
        for raw in ("1:edit:4:-:named:201:eA==:eA==", "1:edit:5:/:params:@@:eA==",
                    "1:edit:4:-:named:021:eA==", "1:edit:4:-:params:eA==:eQ=="):
            with self.assertRaises(ValueError):
                project.parse_sites(raw)

    def test_python_named_inputs_are_bound_before_the_same_type_checks(self):
        import ast
        import self_correction as sc
        target = b"def area(x: int,y: int) -> int: return x // y"
        order = mixed_worker.named_inputs(ast.parse(target).body[0], 2)
        for args, roles in (("x=a,y=c", [0,2,1]), ("y=c,x=a", [0,2,1]), ("x=c,y=a", [2,0,1])):
            source = f"def volume(a: int,b: int,c: int) -> int: return area({args}) - b"
            self.assertEqual(sc.python_roles(source.encode(), "volume", "area", target), roles)
            fn = ast.parse(source).body[0]
            mixed_worker.bind_named(fn, {"area": order})
            mixed_worker.validate_body(fn, None, {}, {"area", "volume"})
            call = fn.body[0].value.left
            self.assertEqual(call.keywords, [])
            self.assertEqual([arg.id for arg in call.args], ["abc"[i] for i in roles[:2]])
        for args in ("x=a,x=c", "bad=c,x=a", "a,y=c", "x=a", "x=a,y=other", "x=a,y=c+1",
                     "x=a,y=area(a,b)", "**d", "x=a,y=c,z=b"):
            source = f"def volume(a: int,b: int,c: int) -> int: return area({args}) - b"
            self.assertIsNone(sc.python_roles(source.encode(), "volume", "area", target))
            fn = ast.parse(source).body[0]
            mixed_worker.bind_named(fn, {"area": order})
            with self.assertRaises(ValueError):
                mixed_worker.validate_body(fn, None, {}, {"area", "volume"})
        for signature in ("x, y", "x: int, y: int, /", "x: int, y: int=2", "x: bool,y: int"):
            fn = ast.parse(f"def area({signature}) -> int: return x // y").body[0]
            self.assertIsNone(mixed_worker.named_inputs(fn, 2))

    def compound_case(self, language):
        folder = self.args[0].parent
        if language == "python":
            filename = "box.py"
            source = ("def area(a: int, b: int) -> int: return a // b\n"
                      "def fee(x: int) -> int: return x * 2\n"
                      "def volume(a: int, b: int, c: int) -> int: return area(a,c) - fee(b)")
        else:
            filename = "Box.kt"
            source = ("fun area(a: Int, b: Int): Int = a / b\n"
                      "fun fee(x: Int): Int = x * 2\n"
                      "fun volume(a: Int, b: Int, c: Int): Int = area(a,c) - fee(b)")
        (folder / filename).write_text(source)
        self.args[0].write_text(json.dumps(dict(project="box", languages=[language], files=[filename])))
        self.args[1].write_text('[["volume",[4,4,2],16],["volume",[6,9,3],36]]')
        self.args[2].write_text('[["volume",[18,2,3],58]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        self.draw = [[-6,-16], [0,0], [-4,-9], [0,-5], [10,20], [16,36], [16,36]]

    def chain_case(self, language, inline):
        self.compound_case(language)
        src = self.args[0].parent / ("box.py" if language == "python" else "Box.kt")
        shift = ("def shift(x: int) -> int: return x + 2" if language == "python"
                 else "fun shift(x: Int): Int = x + 2")
        body = src.read_text().replace("fee(b)", "(fee(b) + 2)" if inline else "shift(fee(b))")
        src.write_text(body if inline else shift + "\n" + body)
        self.args[1].write_text('[["volume",[4,3,2],16],["volume",[6,8,3],36]]')
        self.args[2].write_text('[["volume",[18,1,3],58]]')
        self.options["confirm"] = self.repair(*self.args)["plan"]
        self.draw = [[-6,-16], [0,0], [-5,-10], [-1,-6], [10,20], [16,36], [16,36]]
        if not inline:
            self.draw.insert(3, [-2,-12])
            self.draw.insert(5, [-10,-30])
        return src

    def triple_case(self, language, inline):
        src = self.chain_case(language, False)
        extra = ("def extra(x: int) -> int: return x + 2" if language == "python"
                 else "fun extra(x: Int): Int = x + 2")
        body = src.read_text().replace("shift(fee(b))", "(shift(fee(b)) + 2)" if inline else "extra(shift(fee(b)))")
        src.write_text(body if inline else extra + "\n" + body)
        self.args[1].write_text('[["volume",[4,2,2],16],["volume",[6,7,3],36]]')
        self.args[2].write_text('[["volume",[18,0,3],58]]')
        self.draw = [[-6,-16], [0,0], [-6,-11], [-2,-12], [-2,-7], [-8,-28], [10,20], [16,36], [16,36]]
        if not inline:
            self.draw.insert(2, [-2,-12])
            self.draw.insert(5, [-10,-30])
        return src

    def test_three_steps_hold_both_repairs_until_distinguished(self):
        for language in ("python", "kotlin"):
            for inline in (True, False):
                with self.subTest(language=language, inline=inline):
                    src = self.triple_case(language, inline)
                    before = src.read_bytes()
                    opts = dict(clarify=lambda f: dict(request=f["request"], answer=18),
                                approve=lambda f: dict(request=f["request"], confirm=f["plan"]))
                    plan = self.repair(*self.args, **opts)
                    r, run = self.attempt(self.draw + [[20], [18], [16,36,18], [58]], "verified",
                                          confirm=plan["plan"], **opts)
                    review, = r["corrections"]
                    self.assertEqual([[2,0],[1,2],[1,2]], review["steps"])
                    self.assertEqual([2,4], review["adjustment"])
                    self.assertEqual([4,3,2], review["question"]["inputs"])
                    self.assertEqual("pair", review["selected"])
                    self.assertEqual(10 if inline else 12, r["trials"])
                    self.assertEqual(1, sum(["volume",[18,0,3]] in c.args[2]["tests"] for c in run.call_args_list))
                    self.assertEqual(before, src.read_bytes())
                    (self.root / "result.zip").unlink()

    def test_three_steps_disagree_in_the_middle(self):
        self.triple_case("python", False)
        self.draw[4] = [-2,-11]
        plan = self.repair(*self.args)["plan"]
        r, _ = self.attempt(self.draw[:-1] + [[16,36], [0]], "control_failed", confirm=plan)
        self.assertNotIn("corrections", r)

    def test_chain_question_after_both_steps_and_cancel(self):
        for language in ("python", "kotlin"):
            for inline in (True, False):
                with self.subTest(language=language, inline=inline):
                    src = self.chain_case(language, inline)
                    before = src.read_bytes()
                    def cancel(frame):
                        self.assertEqual(frame["question"]["inputs"], [4,4,2])
                        return None
                    opts = dict(clarify=cancel, approve=lambda frame: self.fail("После отмены нет подтверждения"))
                    plan = self.repair(*self.args, **opts)
                    r, run = self.attempt(self.draw, "cancelled", confirm=plan["plan"], **opts)
                    review, = r["corrections"]
                    self.assertEqual(review["steps"], [[2,0],[1,2]])
                    self.assertEqual(review["adjustment"], [2,2])
                    self.assertEqual(review["question"], dict(function="volume", inputs=[4,4,2],
                                                              predicted_single=20, predicted_pair=18))
                    self.assertEqual(len(self.draw), run.call_count)
                    self.assertEqual(before, src.read_bytes())

    def test_chain_pair_and_single_after_one_answer(self):
        for inline, answer in ((False,18), (True,20)):
            with self.subTest(inline=inline):
                src = self.chain_case("python", inline)
                before = src.read_bytes()
                if inline:
                    self.args[2].write_text('[["volume",[18,1,3],24]]')
                opts = dict(clarify=lambda f: dict(request=f["request"], answer=answer),
                            approve=lambda f: dict(request=f["request"], confirm=f["plan"]))
                plan = self.repair(*self.args, **opts)
                r, run = self.attempt(self.draw + [[20], [18], [16,36,answer], [24 if inline else 58]],
                                      "verified", confirm=plan["plan"], **opts)
                self.assertEqual("single" if inline else "pair", r["corrections"][0]["selected"])
                self.assertEqual(8 if inline else 10, r["trials"])
                self.assertEqual([["volume",[18,1,3]]], run.call_args_list[-1].args[2]["tests"])
                self.assertTrue(all(["volume",[18,1,3]] not in c.args[2]["tests"] for c in run.call_args_list[:-1]))
                self.assertEqual(before, src.read_bytes())
                (self.root / "result.zip").unlink()

    def test_chain_reversed_order_does_not_fit_measured_offset(self):
        src = self.chain_case("python", False)
        src.write_text(src.read_text().replace("shift(fee(b))", "fee(shift(b))"))
        plan = self.repair(*self.args)["plan"]
        r, _ = self.attempt(self.draw[:-1] + [[16,36], [0]], "control_failed", confirm=plan)
        self.assertNotIn("corrections", r)

    def test_chain_disagrees_only_on_intermediate_probe(self):
        self.chain_case("python", False)
        # Конечная формула совпадает, но замена умножения сложением
        # внутри fee дала неожиданный ответ на втором открытом входе.
        self.draw[2] = [-5,-11]
        r, _ = self.attempt(self.draw[:-1] + [[16,36], [0]], "control_failed")
        self.assertNotIn("corrections", r)

    def test_chain_no_unsafe_neighbor_or_unrecognized_step(self):
        import self_correction as sc
        steps = [(1,2), (1,-2)]
        top = 2**31 - 1
        self.assertIsNone(sc.adjusted(top, steps))
        # Увеличение вызывает переполнение до обратного сдвига, уменьшение безопасно.
        row = ["volume", [1,top-2,1], 0]
        q = sc.question([row], [2-top], "volume", [0,2,1], steps=steps)
        self.assertEqual([1,top-3,1], q["inputs"])
        self.assertEqual((0,-1), (q["predicted_single"], q["predicted_pair"]))
        self.assertIsNone(sc.question([row], [2-top], "volume", [0,1,1], steps=steps))
        for expr in ("fee(b) + True", "fee(b) / 2", "fee(b) + c", "2 * fee(b)", "fee(b+2)",
                     "fee(b) * 1000000000", "fee(b) + 1 + 1"):
            body = f"def volume(a,b,c): return area(a,c) - ({expr})"
            self.assertIsNone(sc.python_shape(body.encode(), "volume", "area", None, ["fee"]))
        for suffix in ("tail:+:2", "tail:/:2:via:ZmVl", "tail:+:00:via:ZmVl",
                       "via:ZmVl:via:ZmVl:via:ZmVl:via:ZmVl", "tail:+:2:via:ZmVl:via:ZmVl:via:ZmVl"):
            with self.assertRaises(ValueError):
                project.parse_sites("1:edit:4:-:args:021:" + suffix)

    def test_compound_shift_and_inconsistent_measurement(self):
        import self_correction as sc
        self.compound_case("python")
        file = self.args[0].parent / "box.py"
        file.write_text(file.read_text().replace("x * 2", "x + 4"))
        # Для прежних ответов на втором входе требовалось 18. Здесь 9 + 4 = 13.
        r, _ = self.attempt(self.draw[:6] + [[16,36], [0]], "control_failed",
                            confirm=self.repair(*self.args)["plan"])
        self.assertNotIn("corrections", r)
        sample = sc.question([["volume",[4,4,2],16]], [-6], "volume", [0,2,1], (1,4))
        self.assertEqual(([4,5,2], 18, 17), (sample["inputs"], sample["predicted_single"], sample["predicted_pair"]))

    def test_compound_kotlin_two_branches_and_fresh_question(self):
        self.compound_case("kotlin")
        r, run = self.attempt(self.draw, "needs_example")
        self.assertEqual(7, run.call_count)
        self.assertEqual([4,5,2], r["agent_question"]["inputs"])
        self.assertEqual([0,2,1], r["corrections"][0]["roles"])
        self.assertEqual([2,0], r["corrections"][0]["adjustment"])

    def test_compound_python_dialogue_keeps_both_boards_and_control(self):
        self.compound_case("python")
        def clarify(frame):
            self.assertEqual([4,5,2], frame["question"]["inputs"])
            return dict(request=frame["request"], answer=18)
        def approve(frame):
            return dict(request=frame["request"], confirm=frame["plan"])
        settings = dict(clarify=clarify, approve=approve)
        plan = self.repair(*self.args, **settings)
        r, run = self.attempt(self.draw + [[20], [18], [16,36,18], [58]], "verified",
                              confirm=plan["plan"], **settings)
        self.assertEqual(("pair", 8), (r["corrections"][0]["selected"], r["trials"]))
        self.assertEqual(["area", "volume"], [e["function"] for e in r["changes"]])
        self.assertEqual([["volume", [18,2,3]]], run.call_args_list[-1].args[2]["tests"])

    def test_role_transfer_needs_the_same_returned_value(self):
        import function_history
        fn = dict(name="cost", line=1, parameters=2)
        def signature(body):
            return function_history.simple_formula("python", body.encode(), fn)
        direct = "def cost(x: int,y: int) -> int: return x-y"
        local = "def cost(x: int,y: int) -> int:\n    s = x-y\n    return s"
        self.assertIsNotNone(signature(direct))
        self.assertEqual(signature(direct), signature(local))
        for changed in (local.replace("return s", "return y"), local.replace("s =", "x =").replace("return s", "return x"),
                        local + "\n    return x", local.replace("x-y","x-y+1"), "import other\n" + local):
            self.assertIsNone(signature(changed))

    def test_role_transfer_after_local_rename_and_reformat(self):
        for language, old, updated, swapped in (
                ("python", "def subtotal(a: int,b: int) -> int: return a-b",
                 "def subtotal(price: int, count: int) -> int:\n    total = price - count\n    return total", "count - price"),
                ("kotlin", "fun subtotal(a: Int,b: Int): Int = a-b",
                 "fun subtotal(price: Int, count: Int): Int {\n    val total = price - count\n    return total\n}", "count - price")):
            with self.subTest(language=language):
                folder = self.sample / language
                src = next(folder.glob("*mounts.*"))
                self.args = (folder / "project.json", *self.args[1:])
                (self.root / ".stand").mkdir(exist_ok=True)
                self.args[1].write_text('[["subtotal",[3,2],6],["subtotal",[4,2],8]]')
                self.args[2].write_text('[["subtotal",[5,3],15]]')
                for i, body in enumerate((old, updated, updated.replace("price - count", swapped))):
                    src.write_text(body)
                    out = self.root / (language + str(i))
                    out.mkdir()
                    plan = self.repair(*self.args, stand=self.root)
                    candidates = plan["function_history"]["prior_revisions"]
                    self.assertEqual(int(i == 1), len(candidates))
                    # Проверяем смену ролей даже при совпадении наблюдаемых ответов.
                    values = [[1,2], [6,8], [6,8], [15]]
                    if i != 1:
                        values.insert(1, [5,6])
                    r, calls = self.attempt(values, "verified", confirm=plan["plan"], out=out)
                    self.assertEqual(("single" if i == 1 else "no_match"), r["cloud_priority"])
                    if i == 1:
                        self.assertIn("price * count", calls.call_args_list[1].args[2]["program"][src.name])
                    self.assertEqual(body, src.read_text())

    def test_compound_python_single_wins_and_cancel_keeps_original(self):
        self.compound_case("python")
        src = self.args[0].parent / "box.py"
        before = src.read_bytes()
        self.args[2].write_text('[["volume",[18,2,3],24]]')
        def approve(frame):
            return dict(request=frame["request"], confirm=frame["plan"])
        for cancel in (True, False):
            def clarify(frame):
                return None if cancel else dict(request=frame["request"], answer=20)
            settings = dict(approve=approve, clarify=clarify)
            plan = self.repair(*self.args, **settings)
            if cancel:
                self.attempt(self.draw, "cancelled", confirm=plan["plan"], **settings)
            else:
                r, _ = self.attempt(self.draw + [[20], [18], [16,36,20], [24]], "verified",
                                    confirm=plan["plan"], **settings)
                self.assertEqual("single", r["corrections"][0]["selected"])
                self.assertEqual(["volume"], [e["function"] for e in r["changes"]])
            self.assertEqual(before, src.read_bytes())

    def test_compound_unsupported_branch_and_shared_operand(self):
        import self_correction as sc
        self.compound_case("python")
        file = self.args[0].parent / "box.py"
        original = file.read_text()
        file.write_text(original.replace("x * 2", "2 * x"))
        plan = self.repair(*self.args)["plan"]
        r, _ = self.attempt(self.draw[:6] + [[16,36], [0]], "control_failed", confirm=plan)
        self.assertNotIn("corrections", r)
        self.assertIsNone(sc.question([["price",[4,2,4],16]], [-6], "price", [0,1,0], [2,0]))
        self.assertIsNone(sc.python_roles(original.encode(), "volume", "area", via="other"))
        self.assertIsNone(sc.python_roles(original.replace("fee(b)", "fee(b+1)").encode(),
                                          "volume", "area", via="fee"))

    def test_kotlin_question_changes_only_the_external_argument(self):
        source = ("fun area(a: Int, b: Int): Int = a / b\n"
                  "fun volume(a: Int, b: Int, c: Int): Int = area(a,c) - b")
        folder = self.args[0].parent
        (folder / "Box.kt").write_text(source)
        self.args[0].write_text(json.dumps(dict(project="box", languages=["kotlin"], files=["Box.kt"])))
        self.args[1].write_text('[["volume",[4,8,2],16],["volume",[6,18,3],36]]')
        self.args[2].write_text('[["volume",[18,4,3],58]]')
        plan = self.repair(*self.args)["plan"]
        self.attempt([], "stale", confirm=plan, self_correct=False)
        observations = [[-6,-16], [0,0], [10,20], [16,36], [16,36]]
        result, calls = self.attempt(observations, "needs_example", confirm=plan)
        self.assertEqual(calls.call_count, 5)
        self.assertEqual(result["corrections"][0]["roles"], [0,2,1])
        self.assertEqual(result["agent_question"]["inputs"], [4,9,2])
        self.assertNotIn("predicted", str(result["agent_question"]))
        self.assertEqual((folder / "Box.kt").read_text(), source)

    def test_external_operand_used_twice_needs_an_independent_example(self):
        self.pair_fixture()
        (self.args[0].parent / "app.py").write_text(
            "from amounts import area\ndef volume(a,b,c): return area(a,b) - a")
        self.args[1].write_text('[["volume",[6,2,7],18],["volume",[12,3,8],48]]')
        plan = self.repair(*self.args)["plan"]
        observed = [[-3,-8], [6,24], [9,16], [18,48], [18,48]]
        result, calls = self.attempt(observed, "needs_example", confirm=plan)
        self.assertEqual(result["corrections"][0]["roles"], [0,1,0])
        self.assertIsNone(result["agent_question"]["inputs"])
        self.assertEqual(calls.call_count, 5)

    def test_open_observations_can_refute_coordinates(self):
        self.pair_fixture()
        # Эти измерения соответствуют вычитанию второго параметра,
        # хотя в исходнике вычитается третий.
        self.args[1].write_text('[["volume",[4,8,2],16],["volume",[6,18,3],36]]')
        plan = self.repair(*self.args)["plan"]
        observed = [[-6,-16], [0,0], [10,20], [16,36], [16,36], [0]]
        result, _ = self.attempt(observed, "control_failed", confirm=plan)
        self.assertNotIn("agent_question", result)

    def test_two_boards_need_a_fresh_example_before_control(self):
        self.pair_fixture()
        public = [["volume", [12, 3, 12], 48], ["volume", [6, 2, 6], 18]]
        self.args[1].write_text(json.dumps(public))
        plan = self.repair(*self.args)["plan"]
        observations = [[-8, -3], [24, 6], [16, 9], [48, 18], [48, 18]]
        report, run = self.attempt(observations, "needs_example", confirm=plan)
        self.assertEqual(report["trials"], 4)
        self.assertFalse(self.history.exists())
        self.assertEqual(run.call_count, 5)
        for call in run.call_args_list:
            self.assertEqual(call.args[2]["tests"], [row[:2] for row in public])
        self.assertNotEqual(run.call_args_list[-1].args[2]["program"], run.call_args_list[-2].args[2]["program"])
        question = report["corrections"][0]["question"]
        self.assertEqual(question, dict(function="volume", inputs=[12, 3, 13],
                                        predicted_single=52, predicted_pair=49))
        # Меняем только закрытый ответ. Ход досок и вопрос должны совпасть.
        self.args[2].write_text('[["volume",[11,2,3],15]]')
        new_plan = self.repair(*self.args)["plan"]
        again, _ = self.attempt(observations, "needs_example", confirm=new_plan)
        self.assertEqual(report, again)
        self.args[1].write_text(json.dumps(public + [["volume", question["inputs"], 52]]))
        self.attempt([], "stale", confirm=new_plan)

    def test_second_board_must_actually_match_before_asking(self):
        self.pair_fixture()
        self.args[1].write_text('[["volume",[12,3,12],48],["volume",[6,2,6],18]]')
        plan = self.repair(*self.args)["plan"]
        observations = [[-8, -3], [24, 6], [16, 9], [48, 18]]
        self.attempt(observations + [dict(status="failed")], "failed", confirm=plan)
        report, _ = self.attempt(observations + [[0, 18], [48, 18], [25]], "verified", confirm=plan)
        self.assertNotIn("question", report["corrections"][0])

    def test_self_correction_silent_for_high_cost_and_urgent(self):
        self.pair_fixture()
        self.args[1].write_text(json.dumps([["volume", [12, 3, 12], 48], ["volume", [6, 2, 6], 18]]))
        for settings in (dict(urgent=True), dict(high_cost=True)):
            plan = self.repair(*self.args, **settings)
            report, _ = self.attempt([[-8, -3], [24, 6], [16, 9], [48, 18], [48, 18], [0]],
                                     "control_failed", confirm=plan["plan"], **settings)
            self.assertNotIn("corrections", report)

    def test_urgent_relay_and_high_cost_are_bound_to_plan(self):
        self.pair_fixture()
        urgent = self.repair(*self.args, urgent=True)
        self.attempt([], "stale", urgent=True)
        self.attempt([], "stale", urgent=True, high_cost=True, confirm=urgent["plan"])
        with self.assertRaises(ValueError):
            self.repair(*self.args, urgent="false")
        cautious = self.repair(*self.args, urgent=True, high_cost=True)
        out = self.root / "cautious"
        out.mkdir()
        report, _ = self.attempt(self.cold, "verified", urgent=True, high_cost=True,
                                 confirm=cautious["plan"], out=out)
        self.assertEqual((4, []), (report["trials"], report["relays"]))
        # Чужая точная запись не выключает прогноз на этом проекте.
        self.history.write_text(json.dumps(["b"*64]))
        result, calls = self.attempt(self.warm, "verified", confirm=urgent["plan"], urgent=True)
        self.assertEqual(result["relays"], [dict(reason="urgent", trial=3, examples=2, matched=True)])
        self.assertEqual((3, 0), (result["trials"], result["early_pairs"]))
        self.assertEqual([2, 2, 2, 2, 2, 1], [len(c.args[2]["tests"]) for c in calls.call_args_list])
        self.assertEqual(report["result"], result["result"])

    def test_budget_relay_has_no_extra_attempt_and_no_control_hint(self):
        self.pair_fixture()
        with patch("repair_project.TRIALS", 2):
            self.attempt(self.singles[:3], "limit")
        with patch("repair_project.TRIALS", 3):
            r, _ = self.attempt(self.warm[:-1] + [[24]], "control_failed")
            self.assertEqual("budget", r["relays"][0]["reason"])
            self.assertFalse(self.history.exists())
            r, _ = self.attempt(self.warm, "verified")
            self.assertEqual((3, 1), (r["trials"], r["pair_trials"]))

    def test_relay_miss_returns_to_singles_and_reuses_partial_result(self):
        self.pair_fixture()
        plan = self.repair(*self.args, urgent=True)
        # Первое совпадение частичное. Сначала А пробует последнюю замену.
        # Затем Б получает уже вычисленный ответ, без повторного запуска.
        replies = self.singles[:3] + [[38, 42], self.singles[-1]]
        r, calls = self.attempt(replies, "no_progress", urgent=True, confirm=plan["plan"])
        self.assertEqual(r["relays"], [dict(reason="urgent", trial=3, examples=2, matched=False)])
        self.assertEqual((4, 1), (r["trials"], r["pair_trials"]))
        self.assertIn("area(a, b) * c", calls.call_args_list[-1].args[2]["program"]["app.py"])
        self.assertFalse(self.history.exists())

    def test_relay_after_singles_starts_with_full_prediction(self):
        self.pair_fixture()
        # Обе одиночные пробы влияют на весь набор. Лишь последняя
        # вместе с первой предсказывает ожидаемые ответы.
        replies = [self.singles[0], self.singles[1], self.singles[-1], self.singles[2]] + self.success
        report, _ = self.attempt(replies, "verified")
        self.assertEqual(report["relays"], [dict(reason="coverage", trial=4, examples=2, matched=True)])
        self.assertEqual(4, report["trials"])

    def test_relay_requires_unique_consistent_effect_on_two_rows(self):
        import repair_project as repair
        board = repair.RepairBoards([dict(a=0, b=1, c=2)] * 2, {0, 1}, [2, 3], expected=[38, 99])
        a, b, c = [(name, dict(function=name, new="+")) for name in "abc"]
        board.observe(a, [34, 93])
        board.observe(b, [6, 9])
        board.observe(c, [6, 9])
        pair = ((a, b), {0, 1})
        self.assertIsNone(board.predicted_pair([((a, b), {0})]))
        self.assertIsNone(board.predicted_pair([pair, ((a, c), {0, 1})]))
        self.assertTrue(board.disputed)
        board.expected = [38, 279]  # сложение в первой строке и умножение во второй
        self.assertIsNone(board.predicted_pair([pair]))
        board.expected = [38, True]
        self.assertIsNone(board.predicted_pair([pair]))
        board.failed = {0}
        self.assertIsNone(board.predicted_pair([((a, b), {0})]))

    def test_false_prediction_can_use_the_last_slot(self):
        import compare_chains
        import compare_relay
        # В очереди 16 вариантов. На последнем месте достаточная одиночная
        # правка. Ложная пара на третьем ходу вытесняет её за предел.
        graph = compare_chains.fixture(16, True)
        rows = [[1, 2] + [4]*13 + [3], [3, 5] + [9]*13 + [8]]
        self.assertEqual(("limit", 16, "miss"), compare_relay.play(graph, rows, {15}, trap=True))
        self.assertEqual(("verified", 16, None), compare_relay.play(
            graph, rows, {15}, trap=True, urgent=True, high_cost=True))

    def test_relay_experiment_includes_cost_of_wrong_forecasts(self):
        import compare_relay
        cases = compare_relay.compare(30)
        self.assertLess(cases["pair"]["urgent_trials"], cases["pair"]["prior_trials"])
        self.assertGreater(cases["long"]["normal_verified"], 0)
        self.assertEqual(30, cases["trap"]["urgent_miss"])
        self.assertEqual(30, cases["trap"]["urgent_trials"] - cases["trap"]["prior_trials"])
        for case in cases.values():
            self.assertEqual(case["prior_trials"], case["careful_trials"])
            self.assertEqual(0, case["urgent_lost"])

    def lesson_case(self, name, *, copy=None, values=None, status="verified", **options):
        src = self.root / name
        shutil.copytree(self.args[0].parent, src)
        for file in ("amounts.py", "app.py"):
            p = src / file
            p.write_text(p.read_text().replace("area", copy or name))
        args = (src / "project.json", *self.args[1:])
        plan = self.repair(*args, **options)
        out = self.root / (name + "_out")
        out.mkdir()
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=values or self.cold):
            report = self.repair(*args, stand=self.root, out=out, confirm=plan["plan"], **options)
        self.assertEqual(status, report["status"], report)
        self.assertEqual(status == "verified", (out / "result.zip").exists())
        return report

    def sources(self):
        import project_lessons as lessons
        self.pair_fixture()
        self.book = lessons.Book(self.root, lessons.scope("local", "python"))
        a = self.lesson_case("former", teach="local")
        self.assertEqual(a["lesson_write"], "saved")
        self.lesson_case("second", teach="local")
        return a["lesson_id"]

    def test_lessons_scoped_opt_in_and_revocable(self):
        import project_lessons as lessons
        import zipfile
        first = self.sources()
        for name, options in (("plain", {}), ("outside", dict(consult="other")),
                              ("careful", dict(consult="local", high_cost=True))):
            self.assertEqual(self.lesson_case(name, **options)["relays"], [])
        self.assertEqual(lessons.Book(self.root, lessons.scope("local", "kotlin")).access(), [])
        answer = self.lesson_case("target", values=self.warm, consult="local")
        self.assertEqual(answer["relays"], [dict(reason="lesson", trial=3, examples=2, matched=True)])
        self.assertEqual(answer["trials"], 3)
        self.assertEqual(len(self.book.access()), 2)
        with zipfile.ZipFile(self.root / "target_out/result.zip") as z:
            self.assertNotIn(b"former", z.read("project/amounts.py"))
            self.assertNotIn(first.encode(), z.read("receipt.json"))
        raw = (self.book.home / self.book.file).read_text()
        for marker in ("amounts", "target", "local", "former", "volume", str(self.root)):
            self.assertNotIn(marker, raw)
        self.assertEqual(self.book.access(forget=first), "forgotten")
        self.assertEqual(self.book.access(forget=first), "absent")
        self.assertEqual(self.lesson_case("later", consult="local")["lesson_decision"], "insufficient")

    def test_lessons_need_different_sources_and_current_permission(self):
        self.pair_fixture()
        self.lesson_case("before", teach="local")
        self.lesson_case("copied", copy="before", teach="local")
        r = self.lesson_case("after", consult="local")
        self.assertEqual("insufficient", r["lesson_decision"])
        self.attempt([], "stale", consult="local")
        plan = self.repair(*self.args, teach="local")
        self.attempt([], "stale", consult="local", confirm=plan["plan"])
        self.attempt([], "stale", teach="other", confirm=plan["plan"])
        with self.assertRaises(ValueError):
            self.repair(*self.args, teach="local", consult="local")
        with self.assertRaises(ValueError):
            self.repair(*self.args, teach="../other")

    def test_lesson_cannot_be_its_own_witness_or_cross_high_cost(self):
        self.sources()
        self.assertEqual("insufficient", self.lesson_case(
            "clone", copy="former", consult="local")["lesson_decision"])
        r = self.lesson_case("fast", values=self.warm, consult="local", urgent=True)
        self.assertEqual(r["relays"][0]["reason"], "urgent")
        self.assertEqual(self.lesson_case("safe", consult="local", high_cost=True)["lesson_decision"], "high_cost")

    def test_lesson_refutation_blocks_transfer_and_does_not_destroy_sources(self):
        self.sources()
        r = self.lesson_case("veto", values=self.warm[:-1] + [[24]], status="control_failed", consult="local")
        self.assertEqual(r["lesson_write"], "refuted")
        self.assertEqual("refuted", self.lesson_case("another", consult="local")["lesson_decision"])
        self.assertEqual([True, True, False], [row[-1] for row in self.book.access()])
        self.book.access(forget=r["lesson_id"])
        self.assertEqual("supported", self.lesson_case("again", consult="local", values=self.warm)["lesson_decision"])

    def test_lesson_open_refutation_and_conflicting_votes(self):
        self.sources()
        # Неудачная пара возвращает ход одиночной правке. Её успех не должен
        # подкрепить опровергнутую подсказку.
        replies = self.singles[:3] + [[2, 3]] + self.success
        report = self.lesson_case("shift", consult="local", values=replies)
        self.assertEqual("refuted", report["lesson_write"])
        self.assertFalse(report["relays"][0]["matched"])
        self.book.access(forget=report["lesson_id"])
        row = self.book.access()[0]
        self.book.access(add=["a"*64, "b"*64, row[2], "c"*64, True], guard=lambda: None)
        self.assertEqual("conflict", self.lesson_case("later", consult="local")["lesson_decision"])

    def test_lesson_ignores_reversed_effects_even_with_exact_numeric_prediction(self):
        self.sources()
        # Действие вычитания поменяло сторону. Сумма сдвигов всё ещё
        # предсказывает цель, но оба одиночных хода от неё удаляют.
        (self.args[0].parent / "app.py").write_text(
            "from amounts import area\ndef volume(a, b, c): return c - area(a, b)")
        self.args[1].write_text('[["volume",[4,2,-4],-8],["volume",[5,2,-6],-12]]')
        self.args[2].write_text('[["volume",[9,3,2],6]]')
        values = [[-6, -8], [-12, -16], [-2, -4], [-8, -12], [-8, -12], [6]]
        r = self.lesson_case("turn", consult="local", values=values)
        self.assertEqual((3, [], "insufficient"), (r["trials"], r["relays"], r["lesson_decision"]))

    def test_lesson_revoked_while_probing_prevents_issue(self):
        first = self.sources()
        responses = iter(self.warm)
        def withdraw(*args):
            value = next(responses)
            if value == self.success[0]:
                self.book.access(forget=first)
            return value
        self.lesson_case("losing", values=withdraw, status="revoked", consult="local")
        self.assertEqual(len(self.book.access()), 1)

    def test_no_lesson_before_full_result_or_after_environment_failure(self):
        import project_lessons as lessons
        self.pair_fixture()
        book = lessons.Book(self.root, lessons.scope("local", "python"))
        self.lesson_case("veto", values=self.cold[:-1] + [[24]], status="control_failed", teach="local")
        self.assertFalse((book.home / book.file).exists())
        self.lesson_case("source_one", teach="local")
        self.lesson_case("source_two", teach="local")
        self.lesson_case("failed", values=self.warm[:3] + [dict(status="failed")], status="failed", consult="local")
        alternative = self.warm[:3] + [dict(status="compile_error")] + self.success[:-1] + [[24]]
        self.lesson_case("unrelated", values=alternative, status="control_failed", consult="local")
        self.assertEqual(len(book.access()), 2)
        (book.home / book.file).write_text("broken")
        self.assertEqual("unavailable", self.lesson_case("newone", consult="local")["lesson_decision"])
        self.assertEqual("unavailable", self.lesson_case("newtwo", teach="local")["lesson_write"])
        self.assertEqual("broken", (book.home / book.file).read_text())

    def train(self):
        out = self.root / "first"
        out.mkdir()
        report, _ = self.attempt(self.cold, "verified", out=out)
        self.assertEqual((4, 0), (report["trials"], report["early_pairs"]))
        keys = json.loads(self.history.read_text())
        self.assertEqual(1, len(keys))
        self.assertEqual(3, len(keys[0]))
        for field in keys[0]:
            self.assertRegex(field, "^[a-f0-9]{64}$")
        self.assertEqual(0o600, self.history.stat().st_mode & 0o777)

    def test_pair_priority_is_earned_and_rechecked_on_fresh_inputs(self):
        self.pair_fixture()
        self.train()
        self.args[1].write_text('[["volume",[10,4,2],42],["volume",[15,2,3],33]]')
        self.args[2].write_text('[["volume",[9,3,1],28]]')
        report, run = self.attempt([[0, 4], [38, 27], [4, 10], [42, 33], [42, 33], [28]],
                                   "verified", confirm=self.repair(*self.args)["plan"])
        self.assertEqual((3, 1), (report["trials"], report["early_pairs"]))
        self.assertEqual([2, 2, 2, 2, 2, 1], [len(c.args[2]["tests"]) for c in run.call_args_list])
        self.assertIn("area(a, b) + c", run.call_args_list[3].args[2]["program"]["app.py"])
        self.assertIn("a * b", run.call_args_list[3].args[2]["program"]["amounts.py"])

    def test_pair_priority_needs_both_observations_and_has_no_extra_budget(self):
        self.pair_fixture()
        self.train()
        old = self.history.read_bytes()
        with patch("repair_project.TRIALS", 2):
            report, _ = self.attempt(self.singles[:3], "limit")
            self.assertEqual(2, report["trials"])
        self.attempt(self.singles[:3] + [dict(status="failed")], "failed")
        report, _ = self.attempt([[2, 3], [34, 3], [2, 9], [2, 3]], "no_progress")
        self.assertEqual(0, report.get("pair_trials", 0))
        self.assertEqual(old, self.history.read_bytes())
        self.attempt(self.warm[:-1] + [[24]], "control_failed")
        self.assertEqual([], json.loads(self.history.read_text()))

    def test_lost_pair_plays_once_then_returns_initiative(self):
        self.pair_fixture()
        self.train()
        # Новое требование a*b*c опровергает прежнюю пару a*b+c.
        self.args[1].write_text('[["volume",[12,3,2],72],["volume",[24,4,3],288]]')
        self.args[2].write_text('[["volume",[11,2,3],66]]')
        previous = json.loads(self.history.read_text())
        report, run = self.attempt(self.singles[:3] + [[38, 99], [8, 18], [72, 288], [72, 288], [66]],
                                   "verified", confirm=self.repair(*self.args)["plan"])
        self.assertEqual((5, 2, 1), (report["trials"], report["pair_trials"], report["early_pairs"]))
        self.assertEqual(5, len({json.dumps(c.args[2]["program"]) for c in run.call_args_list[1:6]}))
        self.assertNotIn(previous[0], json.loads(self.history.read_text()))

    def test_unpublished_or_unverified_pair_does_not_teach(self):
        self.pair_fixture()
        self.attempt(self.cold[:-1] + [[24]], "control_failed")
        self.assertFalse(self.history.exists())
        out = self.root / "occupied"
        out.mkdir()
        (out / "result.zip").write_bytes(b"old")
        self.attempt(self.cold, "exists", out=out)
        self.assertFalse(self.history.exists())
        self.history.symlink_to(self.args[2])
        report, _ = self.attempt(self.cold, "verified")
        self.assertFalse(report["pair_history_available"])
        self.assertTrue(self.history.is_symlink())
        self.assertEqual(25, json.loads(self.args[2].read_text())[0][2])

    def test_pair_never_crosses_project_or_changed_function(self):
        self.pair_fixture()
        self.train()
        other = self.root / "other"
        shutil.copytree(self.args[0].parent, other)
        manifest = self.args[0]
        self.args = (other / manifest.name, *self.args[1:])
        self.attempt([], "stale")
        report, _ = self.attempt(self.cold, "verified", confirm=self.repair(*self.args)["plan"], out=self.sample)
        self.assertEqual(0, report["early_pairs"])
        self.args = (manifest, *self.args[1:])
        src = manifest.parent / "amounts.py"
        src.write_text(src.read_text().replace("//", "%"))
        report, _ = self.attempt(self.cold, "verified", confirm=self.repair(*self.args)["plan"])
        self.assertEqual(0, report["early_pairs"])

    def rename_pair(self):
        for file in ("amounts.py", "app.py"):
            src = self.args[0].parent / file
            src.write_text(src.read_text().replace("area", "base_size"))
        self.options["confirm"] = self.repair(*self.args)["plan"]

    def test_shape_after_rename_and_legacy_exact_priority(self):
        self.pair_fixture()
        self.train()
        data = self.history.read_bytes()
        first = json.loads(data)[0][0]
        self.history.write_text(json.dumps([first]))
        report, _ = self.attempt(self.warm, "verified", out=self.sample)
        self.assertEqual((1, 0), (report["early_pairs"], report["shape_trials"]))
        self.rename_pair()
        self.history.write_text(json.dumps([first]))
        other = self.root / "cold"
        other.mkdir()
        cold, _ = self.attempt(self.cold, "verified", out=other)
        self.history.write_bytes(data)
        warm, run = self.attempt(self.warm, "verified")
        self.assertEqual((4, 3, 1), (cold["trials"], warm["trials"], warm["shape_trials"]))
        self.assertEqual(cold["result"], warm["result"])
        self.assertEqual([2, 2, 2, 2, 2, 1], [len(c.args[2]["tests"]) for c in run.call_args_list])
        self.assertEqual("base_size", warm["changes"][0]["function"])

    def test_kotlin_pair_shape_uses_call_direction_and_parameter_count(self):
        import repair_project as repair
        def shapes(name, extra="", second=""):
            text = (f"fun {name}(a: Int, b: Int{extra}): Int = a / b\n"
                    f"fun volume(a: Int, b: Int, c: Int): Int = {name}(a, b{second}) - c")
            part = project.inspect_language("kotlin", {"Box.kt": text.encode()}, trace="--repair")["Box.kt"]
            functions = {fn["name"]: ("Box.kt", fn) for fn in part["functions"]}
            moves = list(repair.candidates(functions, [{"volume": 0, name: 1}], {0}, set()))
            group = tuple(moves[:2])
            shape = repair.pair_shape("project", group, functions)
            self.assertIsNotNone(shape)
            self.assertEqual(shape, repair.pair_shape("project", group[::-1], functions))
            self.assertNotEqual(shape, repair.pair_shape("other", group, functions))
            functions["volume"][1]["sites"] = [s for s in functions["volume"][1]["sites"] if s["kind"] == "edit"]
            self.assertIsNone(repair.pair_shape("project", group, functions))
            return shape
        previous = shapes("area")
        self.assertEqual(previous, shapes("baseSize"))
        self.assertNotEqual(previous, shapes("baseSize", ", d: Int", ", c"))

    def test_refuted_transfer_preserves_original_exact_observation(self):
        self.pair_fixture()
        self.train()
        data = self.history.read_bytes()
        self.rename_pair()
        self.attempt(self.warm[:3] + [dict(status="failed")], "failed")
        self.assertEqual(data, self.history.read_bytes())
        self.attempt(self.warm[:-1] + [[24]], "control_failed")
        self.assertEqual([json.loads(data)[0][0]], json.loads(self.history.read_text()))
        report, _ = self.attempt(self.cold, "verified")
        self.assertEqual(0, report["early_pairs"])

    def test_same_shape_different_goal_tries_once_and_falls_back(self):
        self.pair_fixture()
        self.train()
        previous = json.loads(self.history.read_text())[0][0]
        self.rename_pair()
        self.args[1].write_text('[["volume",[12,3,2],72],["volume",[24,4,3],288]]')
        self.args[2].write_text('[["volume",[11,2,3],66]]')
        report, _ = self.attempt(self.singles[:3] + [[38, 99], [8, 18], [72, 288], [72, 288], [66]],
                                 "verified", confirm=self.repair(*self.args)["plan"])
        self.assertEqual((5, 2, 1), (report["trials"], report["pair_trials"], report["shape_trials"]))
        self.assertIn(previous, json.loads(self.history.read_text()))

    def test_inconsistent_shapes_and_damaged_records_give_no_priority(self):
        self.pair_fixture()
        self.train()
        old = json.loads(self.history.read_text())[0]
        self.rename_pair()
        self.history.write_text(json.dumps([old, ["a"*64, old[1], "b"*64]]))
        report, _ = self.attempt(self.cold, "verified", out=self.sample)
        self.assertEqual((1, 0), (report["shape_conflicts"], report["shape_trials"]))
        self.history.write_text(json.dumps([old, [old[0], old[1]]]))
        report, _ = self.attempt(self.cold, "verified")
        self.assertFalse(report["pair_history_available"])
        self.assertEqual(0, report["shape_trials"])

    def test_only_shared_effects_rank_pairs_and_only_until_next_copy(self):
        import repair_project as repair
        routes = [{"a": 0, "b": 1, "c": 2}, {"a": 0, "b": 1}, {"c": 0}]
        boards = repair.RepairBoards(routes, {0, 1, 2}, [0, 1, 0])
        def edit(fn, pos):
            return (fn, 1, pos), dict(function=fn)
        a, b, c, other = edit("a", 0), edit("b", 0), edit("c", 0), edit("a", 1)
        boards.observe(a, [1, True, 0])
        boards.observe(c, [1, 2, 1])
        boards.observe(b, [2, 3, 0])
        boards.observe(other, [1, 1, 0])
        with patch("repair_project.candidates", return_value=[]):
            pairs = list(boards.moves({}, set()))
            self.assertEqual(((a, b), {0, 1}), pairs[0])
            self.assertIn(((a, c), {0}), pairs)
            self.assertNotIn((a, other), [group for group, _ in pairs])
            new = repair.RepairBoards(routes, {0}, [1, 1, 0])
            self.assertFalse(list(new.moves({}, set())))

    def test_pair_needs_two_observations_and_recheck(self):
        import zipfile
        values = self.connected()
        old = project.read_snapshot(self.args[0])
        report, run = self.attempt(values + [self.both, self.both, [66]], "verified")
        self.assertEqual((3, 1), (report["trials"], report["pair_trials"]))
        self.assertEqual([("area", 3, 1), ("volume", 3, 1)],
                         [(c["function"], c["pair"], c["witness"]) for c in report["changes"]])
        self.assertEqual(old, project.read_snapshot(self.args[0]))
        self.assertEqual([3, 3, 3, 3, 3, 1], [len(c.args[2]["tests"]) for c in run.call_args_list])
        with zipfile.ZipFile(self.root / "result.zip") as z:
            self.assertIn(b"a * b", z.read("project/amounts.py"))
            self.assertIn(b"area(a, b) * c", z.read("project/app.py"))
            self.assertIn("Доска Б", z.read("repair.txt").decode())
            self.assertEqual(report, json.loads(z.read("receipt.json")))
            self.assertNotIn(b"11, 2, 3", b"".join(z.read(n) for n in z.namelist()))

    def test_pair_does_not_consume_a_new_budget_or_peek_at_control(self):
        values = self.connected()
        with patch("repair_project.TRIALS", 2):
            report, run = self.attempt(values, "limit")
            self.assertEqual((2, 3), (report["trials"], run.call_count))
        self.attempt(values + [self.both, self.before], "unstable")
        _, failed = self.attempt(values + [self.both, self.both, [65]], "control_failed")
        self.assertEqual(6, failed.call_count)
        self.attempt(values + [dict(status="failed")], "failed")
        self.attempt(values + [[72, 288, 0]], "no_progress")
        self.attempt(values[:2] + [dict(status="compile_error")], "no_progress")
        self.attempt(values[:2] + [[8, 18, 99]], "no_progress")
        self.attempt([self.before, [18, 2, 7], [2, 18, 7]], "no_progress")
        # Оба варианта меняли только первый ответ. Случайное улучшение
        # второго ответа не доказывает полезность этой пары.
        self.attempt([self.before, [18, 2, 7], [8, 2, 7], [2, 288, 7]], "no_progress")

    def test_no_pair_after_revocation_or_first_success(self):
        values = self.connected()
        active = True
        def withdraw(*args):
            nonlocal active
            if len(values) == 1:
                active = False
            return values.pop(0)
        _, run = self.attempt(withdraw, "revoked", allowed=lambda: active)
        self.assertEqual(3, run.call_count)
        report, _ = self.attempt([self.before, self.both, self.both, [66]], "verified")
        self.assertEqual(0, report["pair_trials"])
        self.assertEqual(1, report["trials"])

    def test_reject_regression_even_with_better_score(self):
        worse = self.correct.copy()
        worse[2] = 200
        self.attempt([self.original] + [worse] * 5, "no_progress")

    def test_holdout_and_repeat_are_vetoes(self):
        prefix = [self.original, self.partial, self.correct]
        self.attempt(prefix + [self.original], "unstable")
        self.attempt(prefix + [self.correct, [13, 0, 9]], "control_failed")
        self.attempt([self.correct], "no_failure")

    def test_revocation_and_change(self):
        permission = Mock(side_effect=[True, True, False])
        self.attempt([self.original], "revoked", allowed=permission)
        def alter(*args):
            (self.sample / "python/limits.py").write_text("")
            return self.original
        self.attempt(alter, "stale")

    def test_deny_unsafe_output_and_overlapping_examples(self):
        with self.assertRaises(ValueError):
            self.repair(*self.args, **{**self.options, "out": self.args[0].parent})
        self.args[2].write_bytes(self.args[1].read_bytes())
        with self.assertRaises(ValueError):
            self.repair(*self.args)

    def test_ambiguous_or_cyclic_graph(self):
        app = self.sample / "python/app.py"
        for line in ("def loop(): return loop()", "def subtotal(): return 1"):
            app.write_text(app.read_text().split("# end")[0] + "# end\n" + line + "\n")
            with self.assertRaises(ValueError):
                self.repair(*self.args)

    def test_no_boundary_and_no_plan(self):
        self.attempt([], "stale", confirm="wrong")
        with patch("mixed.checked_boundary", return_value=None), patch("mixed.invoke") as run:
            self.assertEqual(self.repair(*self.args, **self.options)["status"], "blocked")
            run.assert_not_called()

    def test_only_failed_branches_need_detailed_locations(self):
        manifest = self.args[0]
        config = json.loads(manifest.read_text())
        for i in range(25):
            path = f"extra{i}.py"
            config["files"].append(path)
            (manifest.parent / path).write_text("".join(
                f"def extra{i}_{j}(x): return x + {j}\n" for j in range(4)))
        manifest.write_text(json.dumps(config))
        with patch("project.inspect_language", wraps=project.inspect_language) as inspect:
            plan = self.repair(*self.args)
            self.options["confirm"] = plan["plan"]
            self.assertEqual((plan["files"], plan["functions"]), (28, 104))
            self.attempt([self.correct], "no_failure")
            self.assertEqual([c.kwargs["trace"] for c in inspect.call_args_list], ["--graph", "--graph"])
            values = [self.original, self.partial, self.correct, self.correct, [13, 0, 8]]
            report, _ = self.attempt(values, "verified")
            self.assertEqual(report["focus"], {"files": 3, "functions": 3})
            deep = [c.args[1] for c in inspect.call_args_list if c.kwargs["trace"] == "--repair"]
            self.assertEqual(len(deep), 1)
            self.assertEqual(set(deep[0]), {"app.py", "amounts.py", "limits.py"})


class ClassRepairTest(unittest.TestCase):
    def test_owner_resolves_both_at_the_graph_and_in_detail(self):
        import repair_project as repair
        sample = project.HERE / "shipping"
        for lang in ("python", "kotlin"):
            with self.subTest(lang=lang):
                args = sample / lang / "project.json", sample / "tests.json", sample / "controls.json"
                _, _, sources, _, public, _, _ = repair.read(*args)
                functions, routes = repair.analyze(lang, sources, public)
                self.assertEqual(routes[0], {"free_delivery": 0, "Shipping.eligible": 1, "Shipping.meets": 2})
                self.assertEqual(routes[3], {"bonus": 0, "Bonus.eligible": 1})
                self.assertEqual(repair.focus(lang, sources, functions, routes, {0}), dict(files=2, functions=3))
                _, change = next(repair.candidates(functions, routes, {0}, set()))
                self.assertEqual(change["function"], "Shipping.meets")
                self.assertEqual(change["new"], ">=")
                changed = repair.edited(sources, [change])
                self.assertEqual([p for p in sources if changed[p] != sources[p]], [change["path"]])

    def test_unknown_receiver_and_rebinding(self):
        import repair_project as repair
        for code in ("def call(x): return x.eligible(1)",
                     "def call(x):\n    a = Rule()\n    a = x\n    return a.eligible(1)",
                     "def call(x):\n    a = Rule()\n    if x: a = x\n    return a.eligible(1)"):
            source = "class Rule:\n    def eligible(self, n): return True\n" + code
            with self.assertRaises(ValueError):
                repair.analyze("python", {"sample.py": source.encode()}, [["call", [1], True]])

    def test_boolean_edits_preserve_comments_and_strings(self):
        import repair_project as repair
        for lang, source, old, new in [
                ("python", 'def active():\r\n    # False\r\n    return False\r\ndef label(): return "False"', "False", "True"),
                ("kotlin", 'fun active(): Boolean = false // false\r\nfun label() = "false"', "false", "true")]:
            data = {"source": source.encode("utf-8-sig")}
            functions, routes = repair.analyze(lang, data, [["active", [], True]])
            repair.focus(lang, data, functions, routes, {0})
            edits = list(repair.candidates(functions, routes, {0}, set()))
            self.assertEqual(len(edits), 1)
            change = edits[0][1]
            self.assertEqual((change["old"], change["new"]), (old, new))
            changed = repair.edited(data, [change])["source"]
            self.assertEqual(changed, data["source"].replace(b"return False", b"return True")
                             .replace(b"= false", b"= true"))

    def test_initializers_and_methods_are_restricted_before_execution(self):
        import ast
        for snippet in ("class Bad:\n    field = 1", "class Bad(Base):\n    pass",
                        "class Bad:\n    def __init__(self, value): self.value = value + 1",
                        "class Bad:\n    def __del__(self): return True"):
            with self.assertRaises(ValueError):
                mixed_worker.class_shape(ast.parse(snippet).body[0])
        for line in ("self.value = 0", "return self.__class__", "return obj.check()", "return self.unknown()"):
            fn = ast.parse("def check(self): " + line).body[0]
            with self.assertRaises(ValueError):
                mixed_worker.validate_body(fn, "Rule", {"Rule": ({"check"}, {"value"})}, {"Rule"})


class StatefulTest(unittest.TestCase):
    def test_dictionary_distinguishes_integer_rules(self):
        import integer_ops as ops
        for op in ops.OPERATIONS:
            self.assertEqual(ops.lookup("python", op.python), ops.lookup("kotlin", op.kotlin))
            self.assertEqual(ops.compare(op, 12, 3)["status"], "same")
            self.assertEqual(ops.compare(op, *op.witness)["status"], "different")
        self.assertIsNone(ops.lookup("python", "/"))
        self.assertEqual(ops.compare(ops.ADD, 2147483647, 1),
                         dict(status="different", python=2147483648, kotlin=-2147483648))
        self.assertEqual(ops.compare(ops.DIV, -3, 2), dict(status="different", python=-2, kotlin=-1))
        self.assertEqual(ops.compare(ops.MOD, -3, 2), dict(status="different", python=1, kotlin=-1))
        self.assertEqual(ops.compare(ops.DIV, 4, 0), dict(status="undefined"))
        with self.assertRaises(ValueError):
            ops.compare(ops.ADD, True, 1)

    def test_lists_are_bounded_and_typed(self):
        import repair_project as repair
        for x in ([], [0, -2, 4], list(range(64))):
            self.assertTrue(repair.valid_input(x))
            self.assertEqual(mixed_worker.encode(x), "a" + ",".join(map(str, x)))
        for x in ([True], [[1]], ["1"], [2147483648], list(range(65))):
            self.assertFalse(repair.valid_input(x))
            with self.assertRaises(ValueError):
                mixed_worker.encode(x)

    def test_only_bounded_loop_and_own_numeric_field(self):
        import ast
        sample = project.HERE / "ledger/python"
        cls = ast.parse((sample / "account.py").read_text()).body[0]
        shapes = {"Account": mixed_worker.class_shape(cls)}
        update = cls.body[1]
        mixed_worker.validate_body(update, "Account", shapes, set(shapes))
        for bad in ("self.balance *= delta", "self.other += delta", "other.balance -= delta",
                    "self.balance = 1", "self.balance += self.balance"):
            fn = ast.parse(f"def apply(self, delta: int): {bad}").body[0]
            with self.assertRaises(ValueError):
                mixed_worker.validate_body(fn, "Account", shapes, set(shapes))
        src = (sample / "report.py").read_text()
        mixed_worker.validate_body(ast.parse(src).body[-1], None, shapes, set(shapes))
        for fragment in ("while True:", "for delta in opening:", "for delta in changes + changes:",
                         "for delta in changes:\n        for delta in changes:"):
            modified = src.replace("for delta in changes:", fragment).replace(
                "        for delta in changes:\n        account", "        for delta in changes:\n            account")
            with self.assertRaises(ValueError):
                mixed_worker.validate_body(ast.parse(modified).body[-1], None, shapes, set(shapes))

    def test_negative_example_expires_only_on_relevant_change(self):
        from repair_project import Rejections
        funcs = {"a": ("a.kt", {}), "b": ("b.kt", {}), "c": ("c.kt", {})}
        memory = Rejections(funcs, [{"a": 0, "b": 1}, {"c": 0}])
        sources = {"a.kt": b"first", "b.kt": b"dependency", "c.kt": b"elsewhere"}
        key = ("b.kt", 2, 5, "-")
        memory.remember(key, sources, {0})
        self.assertTrue(memory.blocked(key, {**sources, "c.kt": b"changed"}))
        self.assertFalse(memory.blocked(key, {**sources, "a.kt": b"changed"}))
        self.assertFalse(memory.blocked(key, {**sources, "b.kt": b"changed"}))
        self.assertFalse(memory.blocked((*key[:-1], "*"), sources))
        self.assertEqual(memory.skipped, 1)

    def test_repair_does_not_retry_disproved_changes_after_independent_fix(self):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            (src / "a.py").write_text("def a(n): return n + 2")
            (src / "b.py").write_text("def b(n): return n - 1")
            args = src / "project.json", root / "tests.json", root / "control.json"
            args[0].write_text('{"project":"test","languages":["python"],"files":["a.py","b.py"]}')
            args[1].write_text('[["a",[0],2],["a",[1],4],["a",[2],5],["b",[7],8]]')
            args[2].write_text('[["b",[10],11]]')
            plan = repair_project.repair(*args)
            values = [[2,3,4,6], [-2,-1,0,6], [0,2,4,6], [2,3,4,8]]
            with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=values) as calls:
                result = repair_project.repair(*args, stand=root, confirm=plan["plan"], out=root)
            self.assertEqual(result, dict(status="no_progress", trials=3, skipped=2))
            self.assertEqual(calls.call_count, 4)
            self.assertFalse((root / "result.zip").exists())


class ProjectMirrorTest(unittest.TestCase):
    def setUp(self):
        import project_mirror
        self.review = project_mirror.review
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

        def side(name, code, tests, control):
            root = self.root / name
            root.mkdir()
            src = root / "src"
            src.mkdir()
            manifest = src / "project.json"
            manifest.write_text(json.dumps(dict(project=name, languages=["python"], files=[name + ".py"])))
            (src / (name + ".py")).write_text(code)
            obj = project_mirror.Side(manifest, root / "tests.json", root / "controls.json", name)
            obj.tests.write_text(json.dumps([[name, [x], x + 1] for x in tests]))
            obj.controls.write_text(json.dumps([[name, [control], control + 1]]))
            return obj

        self.ref = side("start", "def advance(x: int) -> int: return x + 1\n"
                        "def start(n: int) -> int: return advance(n)", [10, 3], -999)
        self.target = side("resume", "def resume(v: int) -> int: return v", [3, 10], -777)
        self.source = self.target.manifest.parent / "resume.py"
        self.args = self.ref, self.target

    def run_checks(self, replies, **kwargs):
        token = self.review(*self.args)["plan"]
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=replies) as calls:
            answer = self.review(*self.args, confirm=token, stand=self.root, **kwargs)
        self.calls = [c.args[2] for c in calls.call_args_list]
        return answer

    def test_initiative_passes_back_without_target_control(self):
        r = self.run_checks([[3, 10], [11, 4], [-998]])
        self.assertEqual((r["status"], r["initiative"], r["examples"]), ("question", "target", [1, 2]))
        self.assertIn("потерялся", r["question"])
        self.assertEqual(r["checks"], ["target.open", "reference.open", "reference.control"])
        self.assertEqual([list(c["program"]) for c in self.calls], [["resume.py"], ["start.py"], ["start.py"]])
        self.assertEqual([c["tests"] for c in self.calls],
                         [[["resume", [3]], ["resume", [10]]], [["start", [10]], ["start", [3]]],
                          [["start", [-999]]]])
        for marker in ("start", "advance", "999", "998", "777", "return"):
            self.assertNotIn(marker, str(r))

    def test_bad_reference_cannot_advise(self):
        for replies in ([[3, 10], [11, 3]], [[3, 10], [11, 4], [42]]):
            r = self.run_checks(replies)
            self.assertEqual((r["status"], r["initiative"]), ("unverified_reference", "reference"))
            self.assertNotIn("examples", r)
            self.assertEqual(len(self.calls), len(replies))

    def test_insufficient_or_control_only_stops_before_peer(self):
        for replies, status in (([[4, 10]], "insufficient"), ([[4, 11], [42]], "control_only")):
            r = self.run_checks(replies)
            self.assertEqual((r["status"], r["initiative"]), (status, "owner"))
            self.assertTrue(all(c.startswith("target.") for c in r["checks"]))

    def test_valid_alternative_is_not_a_defect(self):
        self.source.write_text("def resume(v: int) -> int: return v + 1")
        r = self.run_checks([[4, 11], [-776], [11, 4], [-998]])
        self.assertEqual((r["status"], r["initiative"]), ("alternative", "none"))
        self.assertNotIn("question", r)
        self.assertEqual(r["checks"], ["target.open", "target.control", "reference.open", "reference.control"])

    def test_no_execution_without_matching_rules_and_control(self):
        with patch("mixed.checked_boundary") as boundary:
            with self.assertRaises(ValueError):
                self.review(self.ref, self.ref)
            self.assertEqual(self.review(*self.args)["status"], "planned")
            self.ref.controls.write_text('[["advance",[1],2]]')
            self.assertEqual(self.review(*self.args)["status"], "no_control")
            self.ref.tests.write_text('[["start",[10],11],["start",[3],5]]')
            self.assertEqual(self.review(*self.args)["status"], "different_tasks")
            boundary.assert_not_called()

    def test_snapshot_and_order_bound_to_confirmation(self):
        token = self.review(*self.args)["plan"]
        self.assertEqual(self.review(*reversed(self.args), confirm=token), dict(status="stale"))
        self.assertEqual(self.review(*self.args, confirm=token), dict(status="blocked"))
        with patch("mixed.checked_boundary", return_value=None):
            self.assertEqual(self.review(*self.args, confirm=token, stand=self.root), dict(status="blocked"))
        self.ref.controls.write_text('[["start",[1],2]]')
        self.assertEqual(self.review(*self.args, confirm=token), dict(status="stale"))

    def test_change_during_check_discards_partial_observations(self):
        def replace(*args):
            self.source.write_text("def resume(v: int) -> int: return v + 1")
            return [3, 10]
        self.assertEqual(self.run_checks(replace), dict(status="stale"))
        self.assertEqual(len(self.calls), 1)

    def test_revoke_after_first_check(self):
        active = True

        def revoke(*args):
            nonlocal active
            active = False
            return [3, 10]
        self.assertEqual(self.run_checks(revoke, allowed=lambda: active), dict(status="revoked"))
        self.assertEqual(len(self.calls), 1)


class SelfCheckTest(unittest.TestCase):
    def setUp(self):
        import self_check
        self.checkup = self_check
        self.plan = self_check.check()["plan"]
        self.args = dict(stand=Path("unused"), confirm=self.plan)

    def test_self_check_needs_fresh_plan_and_isolation(self):
        with patch("mixed.invoke") as run:
            self.assertEqual(self.checkup.check(confirm=self.plan)["status"], "blocked")
            with patch("mixed.checked_boundary", return_value=None):
                self.assertEqual(self.checkup.check(**self.args)["status"], "blocked")
            with patch("self_check.CONTROL", self.checkup.CONTROL[:-1]):
                self.assertEqual(self.checkup.check(**self.args)["status"], "stale")
            self.assertEqual(self.checkup.check(**self.args, allowed=lambda: False)["status"], "revoked")
            run.assert_not_called()

    def test_declared_examples_match_live_functions(self):
        import integer_ops
        import repair_project
        def shifted(x, delta):
            return integer_ops.int32(x + delta)
        functions = dict(int32=integer_ops.int32, shifted=shifted, different=repair_project.different)
        for name, args, expected in self.checkup.PUBLIC + self.checkup.CONTROL:
            self.assertIs(functions[name](*args), expected)

    def test_real_sources_roundtrip_with_scripted_answers(self):
        import ast
        original = self.checkup.snapshot()
        clean, damaged = self.checkup.prepare(original)
        self.assertIn(" is type(b)", damaged["repair_project.py"])
        self.assertIn(" < x <", damaged["integer_ops.py"])
        public = [r[2] for r in self.checkup.PUBLIC]
        control = [r[2] for r in self.checkup.CONTROL]
        initial = [False, True, False, False, False, False, True, True]
        partial = [False, *public[1:]]
        replies = iter([initial, partial, [False] * 8, [True] * 8, public, public, control])
        seen = []

        def observe(boundary, language, payload, parse):
            for source in payload["program"].values():
                tree = ast.parse(source)
                for fn in tree.body:
                    mixed_worker.validate_body(fn, None, {}, {"int32", "shifted", "different"})
                compile(tree, "sample.py", "exec")
            seen.append(payload["program"])
            return next(replies)

        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=observe):
            report = self.checkup.check(**self.args)
        self.assertEqual(report["status"], "restored", report)
        self.assertEqual(report["failed_before"], [1, 6, 7])
        self.assertEqual(seen[0], damaged)
        self.assertEqual(seen[-3:], [clean] * 3)
        self.assertTrue(report["unchanged"])
        self.assertEqual(original, self.checkup.snapshot())

    def test_example_success_alone_does_not_restore_original(self):
        answers = [[False, True, False, False, False, False, True, True],
                   [r[2] for r in self.checkup.PUBLIC], [r[2] for r in self.checkup.PUBLIC],
                   [r[2] for r in self.checkup.CONTROL]]
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=answers):
            report = self.checkup.check(**self.args)
        self.assertEqual(report["status"], "mismatch")
        self.assertEqual(report["restored"], ["different"])

    def test_type_predicates_and_constant_limits(self):
        import ast
        for expression in ("type(x) is int", "type(x) is not bool", "type(x) is str", "type(x) is list",
                           "type(x) is not type(y)", "-(2**31) <= x < 2**31"):
            tree = ast.parse("def f(x, y): return " + expression)
            mixed_worker.validate_body(tree.body[0], None, {}, {"f"})
            compile(tree, "case.py", "exec")
            self.assertNotIn("type(", ast.unparse(tree))
        for expression in ("type(x)", "type(1) is int", "x is y", "type(x) is tuple",
                           "type(x) is int is type(y)", "type(x+y) is int",
                           "__forge_same_kind(x, y)", "type(x) is type(y, x)",
                           "2**32", "x**2", "2**y", "2**-1", "3**4"):
            with self.subTest(expression=expression), self.assertRaises(ValueError):
                fn = ast.parse("def f(x, y): return " + expression).body[0]
                mixed_worker.validate_body(fn, None, {}, {"f"})
        for shadow in ("type", "int", "__forge_same_kind"):
            with self.assertRaises(ValueError):
                fn = ast.parse(f"def f(x, {shadow}): return type(x) is int").body[0]
                mixed_worker.validate_body(fn, None, {}, {"f"})

    def test_bare_type_remains_an_external_call(self):
        import repair_project
        with self.assertRaisesRegex(ValueError, "Внешний вызов"):
            repair_project.analyze("python", {"sample.py": b"def f(x): return type(x)"}, [])

    def test_operator_positions_preserve_signs_and_unicode(self):
        import python_inventory
        import ast
        text = "def f(х): return type(х) is not bool and -4 <= х - -2 < +7"
        lines, pos = python_inventory.operators(text, ast.parse(text))
        self.assertEqual([op for _, op in pos[1]], ["is not", "and", "<=", "-", "<"])
        for column, op in pos[1]:
            self.assertTrue(lines[0].startswith(op, column))


class LessonAuditTest(unittest.TestCase):
    def test_open_evidence_has_to_distinguish_the_forecasts(self):
        import self_correction as sc
        self.assertIsNone(sc.compare_open([2], [34], [6], [38]))
        for first in (True, "2", 1):
            self.assertIsNone(sc.compare_open([first, 3], [34, 93], [6, 9], [8, 18]))
        rows = [(-8, 24, 16, 48), (-3, 6, 9, 18), (3, 78, 7, 82)]
        for i in range(3):
            reordered = rows[i:] + rows[:i]
            self.assertEqual(sc.compare_open(*zip(*reordered)), dict(reason="keep_pair", witness=3-i))
        self.assertEqual(sc.compare_open(*zip(*rows[:2])), dict(reason="ambiguous", witness=None))

    def test_stops_and_different_results_are_not_savings(self):
        from lesson_audit import comparison
        passed = dict(status="verified", result="one", trials=3)
        blocked = dict(status="blocked")
        self.assertEqual(comparison(passed, blocked)["outcome"], "lost")
        self.assertEqual(comparison(blocked, passed)["outcome"], "gained")
        self.assertEqual(comparison(passed, dict(passed, result="two"))["outcome"], "different")
        both = comparison(blocked, dict(status="no_failure", trials=0))
        self.assertEqual(both["outcome"], "stopped")
        self.assertEqual(both["trials"], [None, 0])

    def test_pairing_and_isolation(self):
        import compare_lessons
        import lesson_audit
        import linked_check
        public = [row[2] for row in linked_check.PUBLIC]
        control = [row[2] for row in linked_check.CONTROL]
        replies = iter([[False, False, *public[2:]], public, public, control] * 2)

        def invoke(boundary, language, payload, parse):
            if "app.py" in payload["program"]:
                return compare_lessons.simulate(boundary, language, payload, parse)
            return next(replies)

        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", invoke):
            stand = Path(work)
            home = stand / ".stand"
            home.mkdir()
            memory = home / "forge-pairs-v1.json"
            memory.write_bytes(b"untouched")
            pairs = lesson_audit.audit(stand)["pairs"]
            self.assertEqual(list(home.iterdir()), [memory])
            self.assertEqual(memory.read_bytes(), b"untouched")
        self.assertEqual(len(pairs), 11)
        self.assertEqual(pairs["mirror"]["outcome"], "gained")
        self.assertEqual(pairs["partial"]["status"], ["no_progress", "verified"])
        self.assertEqual(pairs["invoice"]["trials"], [4, 3])
        self.assertEqual(pairs["extra"]["trials"], [3, 4])
        self.assertEqual(pairs["ambiguous"]["outcome"], "lost")
        self.assertEqual(pairs["distinct"]["outcome"], "same")
        self.assertEqual(pairs["later"]["decision"], "refuted")
        self.assertEqual(pairs["invoice_again"]["trials"], [4, 4])
        self.assertEqual(pairs["linked"]["outcome"], "same")
        for name in ("outside", "healthy"):
            self.assertEqual(pairs[name]["outcome"], "stopped")

    def test_no_sandbox_no_measurement(self):
        import lesson_audit
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary", return_value=None), \
                patch("mixed.invoke") as run:
            with self.assertRaisesRegex(RuntimeError, "blocked"):
                lesson_audit.audit(Path(work))
            run.assert_not_called()


class CascadeAdviceTest(unittest.TestCase):
    def setUp(self):
        import cascade_library as library
        import transfer_audit as bench
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.history = self.root / "history"
        self.history.mkdir()
        self.bench = bench
        self.case = bench.calculation("python", "charge", [(36,6,5,221),(16,2,3,35),(12,4,2,50)])
        bank = library.Library(self.history, "python")
        bank.rows["pair"] = {"1"*64:["faster"], "2"*64:["faster"]}
        bank.rows["both"] = {"3"*64:["gained","lost"]}
        bank.commit()
        self.file = self.history / bank.filename

    @staticmethod
    def invoke(boundary, language, payload, parse):
        import compare_lessons
        files = payload["program"]
        mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
        return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)

    def test_refuted_lesson_keeps_order_memory_archive_and_control(self):
        import compare_lessons
        import project_lessons
        import zipfile
        bench = self.bench
        raw = self.file.read_bytes()
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=self.invoke) as runner:
            seed = bench.workspace(self.root, self.root / "seed")
            for source in bench.sources("python"):
                bench.run(seed, "python", source, "teach")
            bench.run(seed, "python", dict(bench.targets("python"))["scale"], "consult", self_correct=False)
            book = project_lessons.Book(seed, project_lessons.scope("audit", "python"))
            damaged = (book.home / book.file).read_bytes()
            def attempt(label, library, case):
                folder = bench.workspace(self.root, self.root / label)
                path = folder / ".stand" / book.file
                path.write_bytes(damaged)
                runner.reset_mock()
                result = compare_lessons.run_project(folder, folder, role="consult", group="audit",
                                                     cascade_library=library, **case)
                self.assertEqual(path.read_bytes(), damaged)
                issued = folder / "charge_consult_out/result.zip"
                archive = {}
                if issued.exists():
                    with zipfile.ZipFile(issued) as z:
                        archive = {key:z.read(key) for key in z.namelist()}
                return result, [call.args[2] for call in runner.call_args_list], archive
            before, calls, archive = attempt("before", None, self.case)
            after, probes, issued = attempt("after", self.history, self.case)
            self.assertEqual(after.pop("cascade_advice")["action"], "restore")
            self.assertEqual((after["status"], after["trials"], after["lesson_decision"]), ("verified",4,"refuted"))
            self.assertEqual((after, probes, issued), (before, calls, archive))
            self.assertTrue(archive)
            wrong = dict(self.case, control=[["charge",[12,4,2],51]])
            failed, _, rejected = attempt("wrong", self.history, wrong)
            self.assertEqual(failed["status"], "control_failed")
            self.assertFalse(rejected)
            self.assertEqual(self.file.read_bytes(), raw)
            self.file.write_bytes(b"damaged")
            missing, probes, issued = attempt("broken", self.history, self.case)
            self.assertEqual(missing.pop("cascade_advice")["reason"], "unavailable")
            self.assertEqual((missing, probes, issued), (before, calls, archive))
            self.assertEqual(self.file.read_bytes(), b"damaged")

    def test_question_and_plan_cannot_be_bypassed(self):
        import compare_lessons
        import repair_project
        folder = self.bench.workspace(self.root, self.root / "tie")
        case = self.bench.calculation("python", "length", [(8,4,32,64),(12,4,24,72),(20,4,3,15)])
        with patch("mixed.checked_boundary"), patch("mixed.invoke", self.invoke):
            report = compare_lessons.run_project(folder, folder, role="consult", group="audit",
                                                 cascade_library=self.history, **case)
        self.assertEqual(report["status"], "needs_example")
        self.assertEqual(report["cascade_advice"]["action"], "review")
        self.assertEqual(report["corrections"][0]["remaining"], 2)
        paths = folder / "length_consult/project.json", folder / "tests.json", folder / "controls.json"
        with patch("cascade_library.Library", side_effect=AssertionError):
            plan = repair_project.repair(*paths, consult="audit", cascade_library=self.history)
            self.assertEqual(plan["cascade_mode"], "observe")
            for directory in (None, self.root):
                result = repair_project.repair(*paths, consult="audit", cascade_library=directory, confirm=plan["plan"])
                self.assertEqual(result["status"], "stale")
            for opts in ({}, dict(teach="audit"), dict(consult="audit", urgent=True),
                         dict(consult="audit", high_cost=True), dict(consult="audit", self_correct=False)):
                with self.assertRaises(ValueError):
                    repair_project.repair(*paths, cascade_library=self.history, **opts)

    def test_parameter_roles_and_mismatched_measurement(self):
        import cascade_advice
        import cascade_library as library
        import repair_project as repair
        for language in ("python","kotlin"):
            case = self.bench.calculation(language, "allowance", [(30,6,-30,-150),(42,7,-42,-252),(16,4,-3,-12)], local=False)
            src = {path:text.replace("allowance_base(a, b)", "allowance_base(b, a)").encode()
                   for path,text in case["files"].items()}
            public = [[name, [b,a,c], result] for name,(a,b,c),result in case["public"]]
            functions, graph = repair.analyze(language, src, public)
            repair.focus(language, src, functions, graph, {0,1})
            window = list(repair.candidates(functions, graph, {0,1}, set()))
            first, second, _ = window
            effects = {(first[0], "*"):[210,336], (second[0], "+"):[-25,-36]}
            book = library.Library(self.history, language, form=library.DISCOUNT)
            book.rows["single"] = {"1"*64:["prevented"], "2"*64:["prevented"]}
            book.commit()
            def advise(rows):
                return cascade_advice.observe(self.history, language, window, functions, src, rows, [35,48], effects)
            self.assertEqual(advise(public)["action"], "review")
            self.assertEqual(advise(case["public"])["reason"], "mismatch")
            effects[first[0], "*"][1] = 337
            with patch("cascade_library.Library", side_effect=AssertionError):
                self.assertEqual(advise(public)["reason"], "mismatch")


class PairedTransferTest(unittest.TestCase):
    def setUp(self):
        import cascade_library
        import paired_transfer
        import project_lessons
        import transfer_audit as bench
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.stand = bench.workspace(self.root, self.root / "seed")
        with patch("mixed.checked_boundary"), patch("mixed.invoke", CascadeAdviceTest.invoke):
            for source in bench.sources("python"):
                bench.run(self.stand, "python", source, "teach")
            refusal, _ = bench.run(self.stand, "python", dict(bench.targets("python"))["scale"],
                                   "consult", self_correct=False)
        self.record = refusal["lesson_id"]
        self.book = project_lessons.Book(self.stand, project_lessons.scope("audit", "python"))
        self.library = self.root / "library"
        self.library.mkdir()
        bank = cascade_library.Library(self.library, "python")
        bank.rows["pair"] = {"1"*64: ["faster"], "2"*64: ["faster"]}
        bank.commit()
        self.bank = self.library / bank.filename
        self.audit = paired_transfer.audit
        self.options = dict(stand=self.stand, group="audit", library=self.library, refutation=self.record)
        self.case = bench.calculation("python", "independent", [(36,6,5,221),(16,2,3,35),(12,4,2,50)])
        self.paths = self.prepare(self.case)

    def prepare(self, case):
        src = self.root / case["name"]
        src.mkdir()
        for path, code in case["files"].items():
            (src / path).write_text(code)
        paths = src / "project.json", src / "tests.json", src / "controls.json"
        paths[0].write_text(json.dumps(dict(project=case["name"], languages=["python"], files=list(case["files"]))))
        for path, key in zip(paths[1:], ("public", "control")):
            path.write_text(json.dumps(case[key]))
        return paths

    def test_isolated_third_run_is_opt_in_and_cannot_teach(self):
        def snapshot():
            return {p:p.read_bytes() for p in self.root.rglob("*") if p.is_file()}
        before = snapshot()
        with patch("mixed.checked_boundary") as gate, patch("mixed.invoke", CascadeAdviceTest.invoke):
            preview = self.audit(*self.paths, **self.options)
            gate.assert_not_called()
            self.assertEqual(preview["modes"], ["plain", "consult", "without_refutation"])
            answer = self.audit(*self.paths, **self.options, confirm=preview["plan"])
            self.assertEqual(gate.call_count, 3)
        self.assertEqual(answer["transfer"]["trials"], [4,4])
        self.assertEqual(answer["advice"]["action"], "restore")
        self.assertEqual(answer["without_refutation"]["trials"], [4,3])
        self.assertEqual(answer["without_refutation"]["saved"], 1)
        self.assertNotIn("independent", str(answer))
        self.assertNotIn("12, 4", str(answer))
        self.assertEqual(before, snapshot())

    def test_reject_repeated_source_and_changed_contract_or_library(self):
        import project_lessons
        import transfer_audit
        repeated = self.prepare(next(transfer_audit.sources("python")))
        with patch("mixed.checked_boundary", side_effect=AssertionError):
            with self.assertRaises(ValueError):
                self.audit(*repeated, **self.options)
            positive = next(row for row in self.book.access() if row[4])
            with self.assertRaises(ValueError):
                self.audit(*self.paths, **dict(self.options, refutation=project_lessons.digest(positive)))
            plan = self.audit(*self.paths, **self.options)["plan"]
            for options in (dict(self.options, refutation=None), dict(self.options, library=None)):
                self.assertEqual(self.audit(*self.paths, **options, confirm=plan)["status"], "stale")
            self.bank.write_text('{"both": {}, "pair": {}}')
            self.assertEqual(self.audit(*self.paths, **self.options, confirm=plan)["status"], "stale")
            updated = self.audit(*self.paths, **self.options)["plan"]
            self.paths[2].write_text('[["independent", [12,4,2], 51]]')
            self.assertEqual(self.audit(*self.paths, **self.options, confirm=updated)["status"], "stale")

    def test_no_score_after_revocation_or_unavailable_sandbox(self):
        plan = self.audit(*self.paths, **self.options)["plan"]
        with patch("mixed.checked_boundary", return_value=None) as gate:
            self.assertEqual(self.audit(*self.paths, **self.options, confirm=plan, allowed=lambda: False),
                             dict(status="revoked"))
            gate.assert_not_called()
            self.assertEqual(self.audit(*self.paths, **self.options, confirm=plan),
                             dict(status="unscored", mode="plain", reason="blocked"))
            gate.assert_called_once()

    def test_control_refusal_and_stops_are_not_trial_savings(self):
        import paired_transfer
        good = dict(status="verified", result="one", trials=4)
        other = dict(good, result="other", trials=3)
        failed = dict(status="control_failed", trials=2)
        for left, right, outcome in ((good, failed, "lost"), (failed, good, "gained"),
                                     (failed, failed, "stopped"), (good, other, "different")):
            pair = paired_transfer.compare(left, right)
            self.assertEqual(pair["outcome"], outcome)
            self.assertIsNone(pair["saved"])


class CascadeLibraryTest(unittest.TestCase):
    def setUp(self):
        import cascade_library as library
        import transfer_audit as bench
        self.module = library
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.book = library.Library(self.root, "python")
        self.public = dict(bench.targets("python"))["invoice"]["public"]
        self.other = [["subtotal",[21,3,2],65], ["subtotal",[32,4,3],131]]
        self.unseen = [["charge",[36,6,5],221], ["charge",[16,2,3],35]]
        self.keep = dict(status="verified", result="A", trials=4, lesson_decision="refuted")
        self.fast = dict(status="verified", result="A", trials=3, lesson_decision="supported",
                         relays=[dict(reason="lesson", matched=True)])

    def test_duplicates_self_confirmation_and_harm(self):
        def advise(public):
            return self.module.advise(self.book.rows, "pair", public)
        self.assertEqual(self.module.advise(self.book.rows, "unknown", [])["reason"], "outside")
        renamed = [["name", *row[1:]] for row in reversed(self.public)]
        renamed.extend([renamed[0], ["name", [0,1,0],0]])
        for rows in (self.public, renamed):
            self.assertEqual(self.book.observe("pair", rows, self.keep, self.fast), "faster")
        self.assertEqual(advise(self.unseen)["action"], "abstain")
        self.assertEqual(advise(self.unseen)["samples"], 1)
        self.book.observe("pair", self.other, self.keep, self.fast)
        self.assertEqual(advise(self.public)["action"], "abstain")
        self.assertEqual(advise(self.unseen)["action"], "restore")
        self.assertEqual(self.book.observe("pair", self.public, self.keep, dict(self.fast, result="B")), "harm")
        self.assertEqual(advise(self.unseen)["action"], "keep")
        self.assertEqual(advise(self.public)["reason"], "harm")
        self.assertEqual(self.book.commit(), "saved")
        loaded = self.module.Library(self.root, "python")
        self.assertEqual(loaded.rows, self.book.rows)
        self.assertEqual(self.module.Library(self.root, "kotlin").rows["pair"], {})

    def test_missing_results_do_not_teach(self):
        for status in ("blocked", "timeout", "needs_example", "limit"):
            for state in ("both", "pair"):
                self.assertEqual(self.book.observe(state, self.public, self.keep,
                                                   dict(status=status, trials=0)), "unscored")
        for change in (dict(trials=4), dict(relays=[]), dict(lesson_decision="insufficient")):
            self.assertEqual(self.book.observe("pair", self.public, self.keep, dict(self.fast, **change)), "unscored")
        self.assertEqual(self.book.commit(), "unchanged")
        self.assertFalse(list(self.root.iterdir()))

    def test_corruption_stale_writer_and_link_do_not_replace_history(self):
        old = self.module.Library(self.root, "python")
        self.book.observe("pair", self.public, self.keep, self.fast)
        self.book.commit()
        path = self.root / self.book.filename
        raw = path.read_bytes()
        old.observe("pair", self.other, self.keep, self.fast)
        with self.assertRaises(RuntimeError):
            old.commit()
        self.assertEqual(path.read_bytes(), raw)
        for data in (b'{"pair":{},"both":{},"both":{}}', b'{"both":{},"pair":{"x":["harm"]}}',
                     raw.replace(b"faster",b"unknown"), b"x"*16385):
            path.write_bytes(data)
            with self.assertRaises(ValueError):
                self.module.Library(self.root, "python")
            self.assertEqual(path.read_bytes(), data)
        path.rename(self.root / "other")
        path.symlink_to(self.root / "other")
        with self.assertRaises(OSError):
            self.module.Library(self.root, "python")

    def test_held_out_orders_never_teach_and_failed_run_never_publishes(self):
        import cascade_recovery as recovery
        import compare_lessons
        def invoke(boundary, language, payload, parse):
            files = payload["program"]
            mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
            return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)
        def run(series):
            return recovery.experiment(self.root, "python", library=self.root, series=series)["learning"]
        with patch("mixed.checked_boundary"), patch("mixed.invoke", invoke):
            first = run(0)
            trial = first["test"]
            self.assertEqual(first["signals"], dict(invoice="faster", subtotal="faster", scale="lost", area_plus="gained"))
            self.assertEqual(first["counts"], dict(both=1, pair=2))
            self.assertEqual(trial["charge"]["before"]["action"], "abstain")
            self.assertEqual(trial["charge"]["advice"]["action"], "restore")
            self.assertEqual((trial["charge"]["outcome"], trial["charge"]["trials"]), ("same", [4,3]))
            self.assertEqual(trial["length"]["advice"]["action"], "review")
            self.assertEqual(trial["length"]["status"], ["needs_example"] * 2)
            path = self.root / self.book.filename
            raw = path.read_bytes()
            self.assertNotIn(self.module.sample(self.unseen).encode(), raw)
            self.assertNotIn(b"invoice", raw)
            with patch.object(recovery, "transfer_test", side_effect=RuntimeError("blocked")):
                with self.assertRaises(RuntimeError):
                    run(1)
            self.assertEqual(path.read_bytes(), raw)
            again = run(0)
            self.assertEqual(again["write"], "unchanged")
            self.assertEqual(again["test"]["charge"]["before"], trial["charge"]["advice"])
            self.assertEqual(run(1)["counts"], dict(both=1, pair=3))


class DiscountCascadeTest(unittest.TestCase):
    def test_open_refutation_is_not_control_failure_or_a_timeout(self):
        import cascade_library as library
        before = dict(status="verified", result="ok", lesson_write="refuted", trials=4,
                      relays=[dict(reason="lesson", matched=False)])
        after = dict(status="verified", result="ok", trials=3, corrections=[dict(reason="prefer_single")])
        self.assertEqual(library.signal("single", before, after), "prevented")
        for changed in (dict(status="control_failed"), dict(status="timeout"), dict(lesson_write=None),
                        dict(relays=[dict(reason="lesson", matched=True)]), dict(trials=3)):
            self.assertIsNone(library.signal("single", dict(before, **changed), after))
        for changed in (dict(status="blocked"), dict(corrections=[]), dict(lesson_write="refuted")):
            self.assertIsNone(library.signal("single", before, dict(after, **changed)))
        self.assertEqual(library.signal("single", before, dict(after, result="other")), "harm")
        self.assertEqual(library.advise({"single": {"1":["prevented"], "2":["prevented"],
                                                    "3":["harm"]}}, "single", [])["action"], "keep")

    def test_direct_negative_examples_only(self):
        import cascade_discount as discount
        for language in ("python", "kotlin"):
            case = discount.order(language, "sample", [(2,2,2),(6,3,6),(18,3,4)], single=True)
            del case["control"]
            self.assertEqual(discount.classify(language, case), "single")
            positive = discount.order(language, "sample", [(2,2,-2),(6,3,6),(18,3,4)], single=True)
            self.assertEqual(discount.classify(language, positive), "unknown")
            case["files"] = discount.bench.calculation(language, "sample", [])["files"]
            self.assertEqual(discount.classify(language, case), "unknown")

    def test_independent_libraries_and_two_orders(self):
        import cascade_discount as discount
        import cascade_library as library
        import compare_lessons
        def invoke(boundary, language, payload, parse):
            files = payload["program"]
            mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
            return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", invoke):
            root = Path(work)
            report = discount.experiment(root, "python", root)
            self.assertEqual(report["write"], "saved")
            self.assertEqual(report["advice"]["allowance"]["action"], "review")
            self.assertEqual(report["advice"]["charge"]["action"], "restore")
            result = report["test"]
            self.assertTrue(result["open_refuted"] and result["preserved"])
            for tag in ("first", "next", "late"):
                self.assertEqual(result[tag]["outcome"], "same")
                self.assertEqual(result[tag]["trials"], [4,3])
            self.assertEqual(result["next"]["decisions"], ["refuted", "supported"])
            self.assertEqual(discount.experiment(root, "python", root)["write"], "unchanged")
            self.assertEqual(library.Library(root, "python").rows, {"both":{}, "pair":{}})
            rows = library.Library(root, "python", form=library.DISCOUNT).rows
            self.assertEqual({state:len(values) for state,values in rows.items()}, {"single":2, "pair":2})
            self.assertEqual(library.Library(root, "kotlin", form=library.DISCOUNT).rows, {"single":{}, "pair":{}})


class CascadeRecoveryTest(unittest.TestCase):
    def test_require_open_evidence_for_restoring_pair(self):
        import cascade_recovery as recovery
        for language in ("python", "kotlin"):
            cases = dict(recovery.bench.targets(language))
            for tag, state in (("scale", "both"), ("area_plus", "both"), ("invoice", "pair"),
                               ("scale_example", "single"), ("direct", "unknown")):
                c = cases[tag]
                del c["control"]
                self.assertEqual(recovery.classify(language, c["name"], c["files"], c["public"]), state)
            self.assertEqual(recovery.classify(language, "x", {}, []), "unknown")

    def test_restore_one_refutation_only(self):
        import cascade_recovery as recovery
        import project_lessons as lessons
        good = ["0"*64]*4 + [True]
        bad = ["1"*64]*4 + [False]
        with tempfile.TemporaryDirectory() as work:
            for i, (record, before) in enumerate(((good, []), (bad, []), (["2"*64], [good]))):
                with self.assertRaises(RuntimeError):
                    recovery.replay(Path(work), Path(work) / str(i), "python", {},
                                    json.dumps([good,bad]).encode(), lessons.digest(record),
                                    json.dumps(before).encode())

    def test_scoped_replay_and_price_without_review(self):
        import cascade_recovery as recovery
        import compare_lessons
        def invoke(boundary, language, payload, parse):
            files = payload["program"]
            mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
            return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", invoke):
            root = Path(work)
            folder = root / ".stand"
            folder.mkdir()
            memory = folder / recovery.project_lessons.Book(root, recovery.project_lessons.scope("audit", "python")).file
            memory.write_bytes(b"untouched")
            report = recovery.experiment(root, "python")
            self.assertEqual([memory], list(folder.iterdir()))
            self.assertEqual(memory.read_bytes(), b"untouched")
        self.assertEqual(report["decisions"]["scale"], report["decisions"]["area_plus"])
        for mode, runs in report["results"].items():
            invoice = runs["invoice"]
            self.assertEqual(invoice["scoped"], invoice["remove"])
            self.assertEqual([invoice[k]["trials"] for k in ("keep", "scoped")], [4,3])
            self.assertEqual(invoice["scoped"]["status"], "verified")
            for tag in ("scale", "area_plus"):
                self.assertEqual(runs[tag]["scoped"], runs[tag]["keep"])
                if mode == "review":
                    self.assertTrue(all(r["status"] == "needs_example" for r in runs[tag].values()))
        stress = report["results"]["stress"]
        self.assertTrue(stress["scale"]["remove"]["refuted"])
        self.assertEqual(stress["scale"]["scoped"]["status"], "verified")
        self.assertEqual(stress["area_plus"]["scoped"]["status"], "control_failed")
        self.assertEqual(stress["area_plus"]["remove"]["status"], "verified")


class TransferAuditTest(unittest.TestCase):
    def test_isolated_refutation_and_independent_control(self):
        import compare_lessons
        import transfer_audit as audit
        cases = dict(audit.targets("python"))
        for key in ("files", "public"):
            self.assertEqual(cases["area_plus"][key], cases["scale"][key])
        self.assertNotEqual(cases["area_plus"]["control"], cases["scale"]["control"])
        self.assertEqual(cases["scale"]["control"], cases["scale_example"]["control"])
        self.assertEqual(cases["scale"]["public"], cases["scale_example"]["public"][:-1])

        def invoke(boundary, language, payload, parse):
            files = payload["program"]
            mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
            return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)

        def measure(keys):
            selected = [(key, cases[key]) for key in keys]
            with patch.object(audit, "targets", return_value=selected), patch("mixed.checked_boundary"), \
                    patch("mixed.invoke", invoke):
                return audit.audit(stand, "python")

        with tempfile.TemporaryDirectory() as work:
            stand = Path(work)
            home = stand / ".stand"
            home.mkdir()
            memory = home / "forge-pairs-v1.json"
            memory.write_bytes(b"untouched")
            keys = ["area_plus", "scale", "invoice", "direct", "scale_example"]
            report = measure(keys)
            reversed_order = measure(["scale", "invoice", "direct", "scale_example", "area_plus"])
            self.assertEqual([memory], list(home.iterdir()))
            self.assertEqual(b"untouched", memory.read_bytes())
        pairs = report["pairs"]
        for key in keys:
            for field in ("status", "trials", "outcome", "open_match", "refuted"):
                self.assertEqual(pairs[key][field], reversed_order["pairs"][key][field])
        self.assertEqual(pairs["area_plus"]["first"], "plain")
        self.assertEqual(pairs["scale"]["first"], "consult")
        self.assertEqual(pairs["invoice"]["trials"], [4,3])
        self.assertEqual(pairs["direct"]["status"], ["needs_example"] * 2)
        self.assertEqual(pairs["scale_example"]["outcome"], "same")
        self.assertIsNone(pairs["scale_example"]["open_match"])
        self.assertEqual(report["setup"]["trials"], 8)
        self.assertNotIn("lesson_id", json.dumps(report))

        for name in ("area_plus", "scale"):
            self.assertEqual(pairs[name]["status"], ["needs_example"] * 2)
            self.assertFalse(pairs[name]["refuted"])
            for reviews in pairs[name]["corrections"]:
                self.assertEqual(reviews[0]["question"], dict(function="drawing", inputs=[12,3,13],
                                                              predicted_single=52, predicted_pair=49))
        before, after = (report["cascade"][key] for key in ("without_review", "with_review"))
        self.assertEqual(report["cascade"]["passing_row"], after)
        self.assertEqual(before["trials"], [3,4])
        self.assertEqual(after["trials"], [4,3])
        self.assertTrue(before["changed"])
        self.assertFalse(after["changed"])
        self.assertEqual((before["next_decision"], after["next_decision"]), ("refuted", "supported"))

    def test_one_failed_example_can_raise_a_question_but_cannot_select_a_winner(self):
        import compare_lessons as c
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", c.simulate):
            root = Path(work)
            (root / ".stand").mkdir()
            for i in range(2):
                c.run(root, root, f"source{i}", [(12+i,3,2), (24+i,4,3), (11+i,2,3)], "teach")
            book, = (root / ".stand").glob("forge-lessons-*.json")
            original = book.read_bytes()
            for kind in ("pair", "scale"):
                for n in range(3):
                    shown = [(12,3,12)] + [(0,i+1,0) for i in range(n)]
                    report = c.run(root, root, f"job{n}{kind}", shown + [(18,3,4)], "consult", kind)
                    self.assertEqual(report["status"], "needs_example")
                    self.assertEqual(report["corrections"][0]["question"]["inputs"], [12,3,13])
                    self.assertEqual(book.read_bytes(), original)
                    report = c.run(root, root, f"answer{n}{kind}", shown + [(12,3,13),(18,3,4)], "consult", kind)
                    self.assertEqual(report["status"], "verified")
                    self.assertEqual(len(report["changes"]), 2 if kind == "pair" else 1)

    def test_passing_row_cannot_disable_the_review_in_any_position(self):
        import compare_lessons as c
        for position in range(3):
            with self.subTest(position=position), tempfile.TemporaryDirectory() as work, \
                    patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=c.simulate) as invoke:
                root = Path(work)
                (root / ".stand").mkdir()
                for i in range(2):
                    c.run(root, root, f"source{i}", [(12+i,3,2), (24+i,4,3), (11+i,2,3)], "teach")
                book, = (root / ".stand").glob("forge-lessons-*.json")
                original = book.read_bytes()
                rows = [(12,3,12), (6,2,6)]
                rows.insert(position, (0,1,0))
                invoke.reset_mock()
                first = c.run(root, root, "drawing", rows + [(18,3,4)], "consult", "scale")
                self.assertEqual(first["status"], "needs_example")
                self.assertEqual(first["corrections"][0]["question"]["inputs"], [12,3,13])
                for call in invoke.call_args_list:
                    self.assertEqual([list(row) for row in rows], [x for _, x in call.args[2]["tests"]])
                self.assertEqual(book.read_bytes(), original)
                second = c.run(root, root, "invoice", [(18,3,4), (20,4,2), (14,2,3)], "consult")
                self.assertEqual((second["status"], second["lesson_decision"], second["trials"]),
                                 ("verified", "supported", 3))

    def test_passing_dependency_still_participates_in_every_real_probe(self):
        import compare_lessons as c
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"):
            root = Path(work)
            (root / ".stand").mkdir()
            def invoke(boundary, language, payload, parse):
                if "box" not in payload["program"]["app.py"]:
                    return c.simulate(boundary, language, payload, parse)
                self.assertEqual(["area", [0,1]], payload["tests"][0])
                return [0] + c.simulate(boundary, language, dict(payload, tests=payload["tests"][1:]), parse)
            with patch("mixed.invoke", invoke):
                for i in range(2):
                    c.run(root, root, f"source{i}", [(12+i,3,2), (24+i,4,3), (11+i,2,3)], "teach")
                files = {"amounts.py": "def area(a: int, b: int) -> int: return a // b",
                         "app.py": "from amounts import area\ndef box(a: int, b: int, c: int) -> int: return area(a, b) - c"}
                public = [["area",[0,1],0],["box",[12,3,12],48],["box",[6,2,6],18]]
                report = c.run_project(root, root, "box", files, public, [["box",[18,3,4],24]], "consult")
                self.assertEqual(report["status"], "needs_example", report)
                self.assertEqual(report["corrections"][0]["remaining"], 2)
                self.assertNotIn("lesson_write", report)

    def test_local_result_requires_one_unchanged_binding(self):
        import self_correction as sc
        py = "def draw(a,b,c):\n    value = area(c,a)\n    return value - b"
        self.assertEqual(sc.python_roles(py.encode(), "draw", "area"), [2,0,1])
        for bad in (py.replace("value - b", "a - b"), py.replace("value", "c"),
                    py.replace("value =", "value = t ="), py.replace("area(c,a)", "area(c,a) + 1"),
                    py.replace("return", "value = a\n    return"), py.replace("area(c,a)", "area(c+1,a)")):
            self.assertIsNone(sc.python_roles(bad.encode(), "draw", "area"))
        kt = "fun draw(a:Int,b:Int,c:Int):Int { val value = area(c,a); return value - b }"
        variants = [kt, kt.replace("value - b", "a - b"), kt.replace("value", "c"),
                    kt.replace("val ", "var "), kt.replace("area(c,a)", "area(c,a) + 1"),
                    kt.replace("return", "val t = a; return"), kt.replace("area(c,a)", "area(c+1,a)")]
        files = {f"Draw{i}.kt": code.encode() for i, code in enumerate(variants)}
        inspected = project.inspect_language("kotlin", files, trace="--repair")
        for i, path in enumerate(files):
            sites = inspected[path]["functions"][0]["sites"]
            minus, = [s for s in sites if s.get("op") == "-"]
            self.assertEqual(minus.get("roles"), [2,0,1] if i == 0 else None, path)

    def test_only_matching_verified_copies_count_as_savings(self):
        import transfer_audit
        import lesson_audit
        ok = dict(status="verified", result="one", trials=3)
        lost = dict(status="control_failed", trials=2)
        rows = [(ok, dict(ok, trials=2)), (ok, lost), (lost, ok), (lost, lost), (ok, dict(ok, result="two"))]
        pairs = {i: dict(lesson_audit.comparison(*row), elapsed_ms=[10, 11]) for i, row in enumerate(rows)}
        totals = transfer_audit.summary(pairs)
        self.assertEqual(totals["issued"], [3,3])
        self.assertEqual(totals["outcomes"], dict(same=1, gained=1, lost=1, stopped=1, different=1))
        self.assertEqual(totals["same_trials"], [3,2])
        self.assertEqual(totals["same_ms"], [10,11])
        self.assertEqual(totals["elapsed_ms"], [50,55])

    def test_infrastructure_fault_does_not_score_as_loss(self):
        import transfer_audit
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary", return_value=None), \
                patch("mixed.invoke") as invoke:
            with self.assertRaisesRegex(RuntimeError, "blocked"):
                transfer_audit.audit(Path(work), "python")
            invoke.assert_not_called()
        for status in ("timeout", "incomplete", "stale", "failed", "revoked"):
            with patch("compare_lessons.run_project", return_value=dict(status=status, trials=1)):
                with self.assertRaisesRegex(RuntimeError, status):
                    transfer_audit.run(Path("."), "kotlin", {"name":"demo"}, "consult")


class AbsenceStudyTest(unittest.TestCase):
    def test_equal_output_is_information_only_after_a_real_comparison(self):
        import absence_study as study
        probe = study.question([["drawing", [12, 3, 12], 48]])
        self.assertEqual(probe, (["drawing", [13, 3, 12], 48], "single"))
        self.assertEqual(study.narrow(probe, True), ("single", probe[0]))
        self.assertEqual(study.narrow(probe, False), ("pair", None))
        for answer in (None, 0, "", "нет"):
            self.assertEqual(study.narrow(probe, answer), ("both", None))
        # На нулевой строке рост первого аргумента меняет только сумму.
        self.assertEqual(study.question([["f", [0, 1, 0], 0]]), (["f", [1, 1, 0], 0], "single"))
        for rows in ([], [["f", [1, 0, 0], 0]], [["f", [12, 3, 12], 50]],
                     [["f", [2, 1, 2], 4]], [["f", [2147483648, 2, 1], 0]]):
            self.assertIsNone(study.question(rows))
        self.assertEqual(study.narrow(None, True), ("both", None))

    def test_order_of_which_operand_to_ask_about(self):
        import absence_study as study
        data = study.grid()
        self.assertEqual(103, data["ties"])
        self.assertEqual(data["ties"], data["old_exact_split"])
        self.assertEqual(0, data["old_change_split"])
        self.assertEqual(data["ties"], data["new_change_split"])
        self.assertEqual(0, data["wrong"])
        self.assertEqual(206, data["missing_kept_both"])
        self.assertEqual(103, data["silence_as_same_wrong"])

    def test_first_missing_link_and_repair_are_separate_from_control(self):
        import absence_study as study
        runs = study.cascade()
        self.assertEqual("hit", runs["no_review"]["forecast"])
        self.assertEqual(4, runs["no_review"]["next_trials"])
        self.assertEqual("control_rejected", runs["valid_pair"]["first_gap"])
        self.assertEqual("extra_trials", runs["valid_pair"]["reverse_gap"])
        self.assertIsNone(study.first_gap({"score": "unscored"}))
        for tag in ("no_witness", "changed"):
            self.assertEqual("needs_example", runs[tag]["status"])
        self.assertEqual("verified", runs["same"]["status"])
        self.assertEqual("control_failed", runs["false_witness"]["status"])
        for tag in ("same", "no_witness", "changed", "false_witness"):
            self.assertFalse(runs[tag]["changed_book"])
            self.assertEqual("verified", runs[tag]["next_status"])
            self.assertEqual("supported", runs[tag]["next_lesson"])
            self.assertEqual(3, runs[tag]["next_trials"])


class CascadeObserverTest(unittest.TestCase):
    def test_only_exact_answers_and_omissions_in_the_forecast(self):
        import cascade_observer as observer
        import transfer_audit as audit
        for language in ("python", "kotlin"):
            def predict(rows):
                case = audit.calculation(language, "sample", rows + [(18,3,4,58)])
                return audit.predict(language, case, False)
            rows = [(12,3,12,48), (6,2,6,18)]
            self.assertEqual(predict(rows).state, "both")
            self.assertTrue(predict(rows).risk)
            self.assertFalse(predict(rows[:1]).risk)
            for value, state in ((49, "pair"), (50, "neither"), (52, "single")):
                for index in range(3):
                    trial = rows.copy()
                    trial.insert(index, (12,3,13,value))
                    result = predict(trial)
                    self.assertEqual((result.state, result.sensitive), (state, (index+1,)))
                    self.assertFalse(result.risk)
            neutral = predict(rows + [(0,1,0,0)])
            self.assertTrue(neutral.risk)
            self.assertEqual((neutral.errors, neutral.passing, neutral.sensitive), (2,1,()))
            for bad in ((-1,2,3,0), (1,0,1,0), (True,1,1,1), (2**30,3,0,0), (1,1,1,False)):
                self.assertIsNone(predict([bad]).risk)
            case = audit.calculation(language, "sample", rows + [(0,1,0,0)])
            del case["control"]
            self.assertEqual(audit.predict(language, case, False), predict(rows))
            case["files"].clear()
            with self.assertRaises(ValueError):
                audit.predict(language, case, False)
        self.assertIsNone(observer.forecast("sample", [], False).risk)

    def test_reverse_trace_requires_each_link_and_a_working_reference(self):
        import cascade_observer as observer
        forecast = observer.forecast("f", [["f",[12,3,12],48], ["f",[6,2,6],18]], False)
        first = dict(status="control_failed", lesson_write="refuted", trials=3,
                     relays=[dict(reason="lesson", matched=True)])
        second = dict(status="verified", lesson_decision="refuted", trials=4)
        reference = dict(status="verified", lesson_decision="supported", trials=3)
        def run(a=first, changed=True, b=second, clean=reference):
            return observer.observe(forecast, a, changed, b, clean)
        self.assertEqual(run()["score"], "hit")
        for missing, case in (
            ("early_pair", run(a=dict(first, relays=[]))),
            ("control_rejected", run(a=dict(first, status="verified"))),
            ("lesson_refuted", run(changed=False)),
            ("next_blocked", run(b=dict(second, lesson_decision="supported"))),
            ("extra_trials", run(b=dict(second, trials=3))),
        ):
            self.assertEqual((case["reverse_gap"],case["actual"]), (missing,False))
        for case in (run(a=dict(first, status="timeout")), run(a=dict(first, status="needs_example")),
                     run(b=dict(second, status="blocked")),
                     run(clean=dict(reference, lesson_decision="insufficient"))):
            self.assertEqual(case["score"], "unscored")
            self.assertIsNone(case["actual"])
            summary = observer.summarize({"before":run(), "after":case}, [("before","after")], "python")
            self.assertEqual(summary["library"], [])

    def test_both_consequences_are_recorded_without_touching_the_working_book(self):
        import compare_lessons
        import transfer_audit as audit
        cases = [(k,v) for k,v in audit.targets("python") if k in ("invoice","area_plus","scale","scale_example")]
        def invoke(boundary, language, payload, parse):
            files = payload["program"]
            mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
            return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)
        with tempfile.TemporaryDirectory() as work, patch.object(audit, "targets", return_value=cases), \
                patch("mixed.checked_boundary"), patch("mixed.invoke", invoke):
            root = Path(work)
            folder = root / ".stand"
            folder.mkdir()
            memory = folder / "forge-lessons-audit.json"
            memory.write_bytes(b"untouched")
            normal = audit.audit(root, "python")["cascade"]
            observed = audit.audit(root, "python", observe=True)["cascade"]
            self.assertEqual(normal, {k:observed[k] for k in normal})
            self.assertNotIn("observation", normal)
            self.assertEqual([memory], list(folder.iterdir()))
            self.assertEqual(memory.read_bytes(), b"untouched")
        report = observed["observation"]
        self.assertEqual(report["scores"], dict(hit=1, false_alarm=1, quiet=3))
        self.assertEqual(report["open_examples"]["scale_example"], dict(state="single", sensitive=[3]))
        self.assertEqual([x["effect"] for x in report["comparisons"]], ["contained", "deferred_success"])
        self.assertEqual([x["saved_next"] for x in report["comparisons"]], [1,0])
        self.assertEqual({x["effect"] for x in report["library"]}, {"contained","deferred_success"})
        for key in ("control", "drawing", "owner", "inputs", "lesson_id", "order.py", "path"):
            self.assertNotIn(key, json.dumps(report["library"]))


class LinkedCheckTest(unittest.TestCase):
    def setUp(self):
        import linked_check
        self.linked = linked_check
        self.expected = [row[2] for row in linked_check.PROBES]
        self.plan = linked_check.check()["plan"]
        self.args = dict(stand=Path("unused"), confirm=self.plan)

    def test_only_confirmed_mode_and_unchanged_sources(self):
        with patch("mixed.checked_boundary") as boundary:
            self.assertEqual(self.linked.check(**self.args, exercise=True)["status"], "stale")
            self.assertEqual(self.linked.check(**self.args, allowed=lambda: False)["status"], "revoked")
            self.assertEqual(self.linked.check(confirm=self.plan)["status"], "blocked")
            data = self.linked.self_check.snapshot()
            data["integer_ops.py"] += b"\n"
            with patch("self_check.snapshot", return_value=data):
                self.assertEqual(self.linked.check(**self.args)["status"], "stale")
            boundary.assert_not_called()

    def test_single_clean_probe_does_not_activate_repair(self):
        with patch("mixed.checked_boundary"), patch("mixed.invoke", return_value=self.expected) as run, \
                patch("self_check.run_copy") as repair:
            self.assertEqual(self.linked.check(**self.args), dict(status="matched", probes=len(self.expected)))
            self.assertEqual(run.call_count, 1)
            self.assertEqual(run.call_args.args[2]["tests"], [row[:2] for row in self.linked.PROBES])
            repair.assert_not_called()

    def test_review_only_after_same_mismatch_twice_even_in_exercise(self):
        wrong = [1, *self.expected[1:]]
        args = dict(stand=Path("unused"), exercise=True, confirm=self.linked.check(exercise=True)["plan"])
        for replies, status in (([wrong, wrong], "review"), ([wrong, self.expected], "unstable"),
                                ([wrong, [False, *wrong[1:]]], "unstable"),
                                ([wrong, dict(status="unsupported")], "unsupported"),
                                ([dict(status="failed")], "failed")):
            with self.subTest(status=status), patch("mixed.checked_boundary"), \
                    patch("mixed.invoke", side_effect=replies) as run, patch("self_check.run_copy") as repair:
                result = self.linked.check(**args)
                self.assertEqual(result["status"], status)
                if status == "review":
                    self.assertEqual(result["functions"], ["valid_input"])
                    self.assertEqual(result["failed"], [1])
                self.assertEqual(run.call_count, len(replies))
                repair.assert_not_called()

    def test_recheck_respects_revocation_and_source_change(self):
        original = self.linked.self_check.snapshot()
        changed = dict(original)
        changed["integer_ops.py"] += b"\n"
        with patch("mixed.checked_boundary"), patch("mixed.invoke", return_value=[False] * len(self.expected)) as run:
            with patch("self_check.snapshot", side_effect=[original, original, changed]):
                self.assertEqual(self.linked.check(**self.args)["status"], "stale")
            self.assertEqual(run.call_count, 1)
            allowed = iter([True, True, True, False])
            self.assertEqual(self.linked.check(**self.args, allowed=lambda: next(allowed))["status"], "revoked")
            self.assertEqual(run.call_count, 2)

    def test_failures_only_at_entry_point_lead_to_inner_function(self):
        import ast
        original = self.linked.self_check.snapshot()
        clean = self.linked.fragments(original)
        public = [row[2] for row in self.linked.PUBLIC]
        control = [row[2] for row in self.linked.CONTROL]
        replies = iter([self.expected, [False, False, *public[2:]], public, public, control])
        seen = []

        def observe(boundary, language, payload, parse):
            for source in payload["program"].values():
                tree = ast.parse(source)
                for fn in tree.body:
                    if isinstance(fn, ast.FunctionDef):
                        mixed_worker.validate_body(fn, None, {}, {"valid_input", "scalar", "int32"})
                compile(tree, "sample.py", "exec")
            seen.append(payload["program"])
            return next(replies)

        plan = self.linked.check(exercise=True)
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=observe):
            report = self.linked.check(stand=Path("unused"), confirm=plan["plan"], exercise=True)
        self.assertEqual(report["status"], "restored", report)
        self.assertEqual(report["failed_before"], [1, 2])
        self.assertEqual(report["chains"], [["valid_input", "int32"]])
        self.assertEqual(seen[0], clean)
        self.assertNotEqual(seen[1]["integer_ops.py"], clean["integer_ops.py"])
        self.assertTrue(all(p["repair_project.py"] == clean["repair_project.py"] for p in seen))
        self.assertEqual(seen[-3:], [clean] * 3)
        self.assertEqual(original, self.linked.self_check.snapshot())

    def test_length_and_map_are_restricted(self):
        import ast
        for expr in ("len(x.encode('ascii'))", "len(x.real)", "len(f(x))", "x.encode()",
                     "map(f, x)", "all(x)", "all(map(x, x))", "all(map(f, x, x))",
                     "all(map(x.f, x))", "all(map(missing, x))", "__forge_length(x, False)",
                     "__forge_all_ints(f, x)"):
            with self.subTest(expr=expr), self.assertRaises(ValueError):
                fn = ast.parse("def check(x): return " + expr).body[0]
                mixed_worker.validate_body(fn, None, {}, {"check", "f"})
        for name in ("map", "all", "f", "__forge_all_ints"):
            with self.assertRaises(ValueError):
                fn = ast.parse(f"def check(x, {name}): return all(map(f, x))").body[0]
                mixed_worker.validate_body(fn, None, {}, {"check", "f"})
        self.assertEqual(mixed_worker.checked_length("ё", True), 2)
        self.assertEqual(mixed_worker.checked_length("ё", False), 1)
        self.assertTrue(mixed_worker.all_ints(bool, []))
        self.assertFalse(mixed_worker.all_ints(bool, [0]))
        for data in ([True], [1] * 65, "12"):
            with self.assertRaises(ValueError):
                mixed_worker.all_ints(bool, data)
        with self.assertRaises(ValueError):
            mixed_worker.all_ints(int, [1])

    def test_unknown_predicate_and_cycle_are_not_hidden(self):
        for name in ("unknown", "check"):
            src = f"def check(x): return all(map({name}, x))".encode()
            with self.assertRaises(ValueError):
                self.linked.repair.analyze("python", {"sample.py": src}, [])

    def test_bad_scalar_does_not_judge_its_own_answers(self):
        def observe(boundary, language, payload, parse):
            return parse(b"ready\n" + json.dumps([1, *self.expected[1:]]).encode())

        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=observe), \
                patch("repair_project.scalar", side_effect=AssertionError):
            result = self.linked.check(**self.args)
        self.assertEqual(result, dict(status="review", failed=[1], functions=["valid_input"]))

    def test_first_single_edit_is_independent_of_example_order_here(self):
        from itertools import permutations
        repair = self.linked.repair
        files = self.linked.fragments(self.linked.self_check.snapshot())
        files["integer_ops.py"] = files["integer_ops.py"].replace(" is int ", " is not int ")
        for module in ("integer_ops", "z_integer_ops"):
            sources = {k.replace("integer_ops", module): v.replace("integer_ops", module).encode()
                       for k, v in files.items()}
            for suite in (self.linked.PUBLIC, self.linked.PUBLIC[:-1]):
                functions, paths = repair.analyze("python", sources, suite)
                repair.focus("python", sources, functions, paths, {0, 1})
                for order in permutations(range(len(paths))):
                    failed = {order.index(0), order.index(1)}
                    moves = repair.candidates(functions, [paths[i] for i in order], failed, set())
                    edit = next(moves)[1]
                    self.assertEqual((edit["function"], edit["old"], edit["new"]), ("int32", "is not", "is"))

    def test_equal_branches_share_the_first_round_even_if_name_is_last(self):
        repair = self.linked.repair
        files = self.linked.fragments(self.linked.self_check.snapshot())
        sources = {k: v.replace("int32", "z_number").encode() for k, v in files.items()}
        functions, paths = repair.analyze("python", sources, self.linked.PUBLIC[:-1])
        repair.focus("python", sources, functions, paths, {0, 1})
        moves = repair.candidates(functions, paths, {0, 1}, set())
        order = [next(moves)[1]["function"] for _ in range(4)]
        self.assertEqual(order, ["z_number", "scalar", "z_number", "scalar"])


def simulate_holdout(boundary, language, payload, parse):
    """Только арифметика закрытого набора выражений, без исполнения исходников."""
    import holdout
    files = payload["program"]
    inner, outer = (("units.py", "order.py") if language == "python" else ("Units.kt", "Order.kt"))
    name = payload["tests"][0][0]
    shared = name == "cartons"
    make = holdout.linked_case if shared else holdout.bench.calculation
    source = make(language, name, [])["files"]
    div = " // " if language == "python" else " / "
    before = files[inner]
    after = files[outer]
    if before not in (source[inner], source[inner].replace(div, " * ")):
        raise ValueError(before)
    operations = [op for op in "-+*" if after == source[outer].replace(" - ", f" {op} ")]
    if len(operations) != 1:
        raise ValueError(after)
    answers = []
    for target, (a, b, c) in payload["tests"]:
        if target != name or a < 0 or b <= 0:
            raise ValueError("Вне общего диапазона")
        if shared:
            c = a
        x = a // b if div in before else a * b
        answers.append({"-": x-c, "+": x+c, "*": x*c}[operations[0]])
    return answers


class HoldoutTest(unittest.TestCase):
    def test_orders(self):
        import holdout
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work, \
                    patch("mixed.checked_boundary"), patch("mixed.invoke", simulate_holdout):
                rows = holdout.experiment(Path(work), language)
                source = dict(holdout.cases(language))
                for field in ("files", "public"):
                    self.assertEqual(source["sum"][field], source["scale"][field])
                self.assertNotEqual(source["sum"]["control"], source["scale"]["control"])
                expected = {
                    "scale-plain": ("verified", [3, 4]),
                    "scale-hint": ("control_failed", [3, 4]),
                    "sum-plain": ("control_failed", [3, 4]),
                    "sum-hint": ("verified", [3, 3]),
                    "scale-warning": ("needs_example", [4, 3]),
                    "sum-warning": ("needs_example", [4, 3]),
                }
                self.assertEqual(rows.keys(), expected.keys())
                for tag, (status, trials) in expected.items():
                    self.assertEqual(rows[tag]["status"], [status, "verified"])
                    self.assertEqual(rows[tag]["trials"], trials)
                    self.assertEqual(rows[tag]["changed"], tag == "scale-hint")
                    self.assertEqual(rows[tag]["extra_next"], trials[1] - 3)
                self.assertEqual(rows["scale-hint"]["lesson"], "refuted")
                self.assertEqual(rows["scale-hint"]["next_decision"], "refuted")
                self.assertEqual(rows["scale-hint"]["score"], "hit")
                self.assertEqual(rows["sum-hint"]["score"], "false_alarm")
                for tag in ("sum-warning", "scale-warning"):
                    self.assertEqual(rows[tag]["next_decision"], "supported")

    def test_linked_inputs_are_not_three_independent_slots(self):
        import holdout
        for language in ("python", "kotlin"):
            case = dict(holdout.linked_cases(language))["scale"]
            name, files, public = (case[k] for k in ("name", "files", "public"))
            forecast = holdout.linked_forecast(language, name, files, public)
            self.assertEqual(forecast.state, "both")
            self.assertTrue(forecast.risk)
            self.assertNotEqual(holdout.cascade_observer.forecast(name, public, False).state, "both")
            unrelated = holdout.bench.calculation(language, name, [])["files"]
            with self.assertRaises(ValueError):
                holdout.linked_forecast(language, name, unrelated, public)

    def test_confirmed_reply_cannot_replace_control_or_refute_the_other_lesson(self):
        import holdout
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work, \
                    patch("mixed.checked_boundary"), patch("mixed.invoke", simulate_holdout):
                jobs = dict(holdout.linked_cases(language))
                for field in ("files", "public"):
                    self.assertEqual(jobs["scale"][field], jobs["sum"][field])
                self.assertNotEqual(jobs["scale"]["control"], jobs["sum"]["control"])
                rows = holdout.experiment(Path(work), language, linked=True)
                self.assertEqual(len(rows), 10)
                self.assertEqual(rows["scale-hint"]["score"], "hit")
                self.assertEqual(rows["scale-hint"]["next_decision"], "refuted")
                self.assertEqual(rows["scale-hint"]["extra_next"], 1)
                self.assertEqual(rows["sum-hint"]["score"], "false_alarm")
                for goal, correct in (("scale", 36), ("sum", 60)):
                    warning = rows[goal + "-warning"]
                    self.assertEqual(warning["status"], ["needs_example", "verified"])
                    self.assertEqual(warning["trials"], [4, 3])
                    for reply in (36, 60):
                        result = rows[f"{goal}-reply{reply}"]
                        status = "verified" if reply == correct else "control_failed"
                        self.assertEqual(result["status"], [status, "verified"])
                        self.assertEqual(result["trials"], [6, 3])
                        self.assertFalse(result["changed"])
                        self.assertEqual(result["next_decision"], "supported")
                        self.assertEqual(result["extra_next"], 0)


class RoleTransferTest(unittest.TestCase):
    def test_isolated_advice_and_one_reserved_trial(self):
        import role_transfer
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work, \
                    patch("mixed.checked_boundary"), patch("mixed.invoke", simulate_holdout):
                results = role_transfer.experiment(Path(work), language)
                self.assertEqual(len(results), 10)
                for key in ("scale", "sum", "one", "two", "same"):
                    row = results[key + "-guard"]
                    self.assertFalse(row["changed"])
                    self.assertEqual((row["status"][1], row["trials"][1]), ("verified", 3))
                    self.assertEqual(row["next_decision"], "supported")
                    if key != "one":
                        self.assertIsNone(row["reserved"])
                self.assertEqual(results["scale-hint"]["next_decision"], "refuted")
                self.assertEqual(results["scale-hint"]["trials"], [3, 4])
                self.assertEqual(results["sum-hint"]["status"][0], "verified")
                for key in ("scale", "sum"):
                    row = results[key + "-guard"]
                    self.assertEqual((row["action"], row["status"][0]), ("isolate_review", "needs_example"))
                self.assertEqual(results["one-hint"]["status"][0], "no_progress")
                trial = results["one-guard"]
                self.assertEqual(trial["status"][0], "verified")
                self.assertEqual(trial["trials"], [2, 3])
                self.assertEqual(trial["reserved"], dict(trial=2, matched=True))
                for key in ("same", "two"):
                    row = results[key + "-guard"]
                    self.assertEqual((row["action"], row["status"][0]), ("consult", "verified"))

    def test_reservation_has_its_own_plan_budget_and_final_control(self):
        import role_transfer as lab
        repair = lab.repair_project
        for cap, control, status in ((1, 108, "limit"), (2, 72, "control_failed"), (2, 108, "verified")):
            with self.subTest(cap=cap, control=control), tempfile.TemporaryDirectory() as work, \
                    patch("mixed.checked_boundary"), patch("mixed.invoke", simulate_holdout), \
                    patch.object(repair, "TRIALS", cap):
                folder = lab.bench.workspace(Path(work), Path(work) / "sample")
                case = dict(lab.jobs("python"))["one"]
                case["control"][0][-1] = control
                result, _ = lab.bench.run(folder, "python", case, None, reserve_single=True)
                self.assertEqual((result["status"], result["trials"]), (status, cap))
                args = (folder / "cartons_plain/project.json", folder / "tests.json", folder / "controls.json")
                normal = repair.repair(*args)["plan"]
                self.assertEqual(repair.repair(*args, reserve_single=True, confirm=normal)["status"], "stale")
                for forbidden in (dict(high_cost=True), dict(urgent=True), dict(consult="audit"),
                                  dict(self_correct=False), dict(teach="audit")):
                    with self.assertRaises(ValueError):
                        repair.repair(*args, reserve_single=True, **forbidden)

    def test_no_inference_from_equal_values_or_mixed_sources(self):
        import role_transfer as lab
        free, linked = (0, 1, 2), (0, 1, 0)
        case = dict(lab.jobs("python"))["scale"]
        public = case["public"]
        for _, args, _ in public:
            args[2] = args[0]
        self.assertEqual(lab.decide([free, free], free, "cartons", public), "review")
        self.assertEqual(lab.decide([free, free], linked, "cartons", public), "isolate_review")
        for keys in ([], [None], [linked, free]):
            self.assertEqual(lab.decide(keys, linked, "cartons", public), "unknown")
        case["files"]["order.py"] = case["files"]["order.py"].replace("amount - a", "amount - b")
        self.assertIsNone(lab.layout("python", case["name"], case["files"], public))

    def test_partial_is_not_replaced_by_a_failed_reservation(self):
        import role_transfer as lab
        calls = []

        def simulate(boundary, language, payload, parse):
            files = payload["program"]
            inner = files["units.py"]
            outer = files["order.py"]
            calls.append((" // " in inner, outer.splitlines()[-1].strip()))
            if calls[-1] == (True, "return amount * a"):
                return [0] * len(payload["tests"])
            return simulate_holdout(boundary, language, payload, parse)

        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", simulate):
            root = Path(work)
            folder = lab.bench.workspace(root, root / "sample")
            case = dict(lab.jobs("python"))["one"]
            result, _ = lab.bench.run(folder, "python", case, None, reserve_single=True)
            self.assertEqual(result["status"], "no_progress")
            self.assertEqual(calls.count((True, "return amount * a")), 1)
            self.assertIn((False, "return amount + a"), calls[3:])
            self.assertIn((True, "return amount + a"), calls[3:])
            self.assertEqual(result["trials"], len(calls) - 1)
            self.assertEqual(result["trials"], 5)


class AnalysisPassTest(unittest.TestCase):
    def test_exact_snapshot_and_no_mutable_alias(self):
        import repair_project as repair
        files = {"first.py": b"one", "second.py": b"two"}

        def parsed(language, sources, *, trace):
            return {p: dict(status="parsed", functions=[{"name": p}]) for p in sources}

        with patch("project.inspect_language", side_effect=parsed) as inspect:
            with repair.analysis_pass(reuse=True) as counts:
                first = repair._inspect("python", files, "--graph")
                first["first.py"]["functions"].clear()
                again = repair._inspect("python", files, "--graph")
                self.assertEqual(len(again["first.py"]["functions"]), 1)
                again.clear()
                self.assertEqual(len(repair._inspect("python", files, "--graph")), 2)
                repair._inspect("python", files, "--repair")
                self.assertEqual(counts, {"calls": 2, "reused": 2})
                repair._inspect("python", dict(reversed(list(files.items()))), "--graph")
                repair._inspect("python", files, "--repair")
                repair._inspect("python", dict(files, **{"first.py": b"one "}), "--graph")
                repair._inspect("python", files, "--graph")
                repair._inspect("kotlin", files, "--graph")
                self.assertEqual(counts, {"calls": 7, "reused": 2})
            repair._inspect("kotlin", files, "--graph")
            self.assertEqual(inspect.call_count, 8)

    def test_failed_or_interrupted_analysis_does_not_survive(self):
        import repair_project as repair
        files = {"a.py": b"sample"}
        ok = {"a.py": dict(status="parsed")}
        with patch("project.inspect_language", side_effect=[{"a.py": dict(status="timeout")}, {}, ok, ok]) as run:
            with self.assertRaisesRegex(RuntimeError, "остановка"):
                with repair.analysis_pass(reuse=True) as counts:
                    for _ in range(4):
                        repair._inspect("python", files, "--graph")
                    self.assertEqual(counts, {"calls": 3, "reused": 1})
                    with self.assertRaises(ValueError):
                        with repair.analysis_pass(reuse=True):
                            pass
                    raise RuntimeError("остановка")
            with repair.analysis_pass(reuse=True) as fresh:
                repair._inspect("python", files, "--graph")
                self.assertEqual(fresh, {"calls": 1, "reused": 0})
            self.assertEqual(run.call_count, 4)

    def test_closed_inputs_are_checked_even_after_graph_reuse(self):
        import repair_project as repair
        import role_transfer as lab
        case = dict(lab.jobs("python"))["one"]
        raw = {name: text.encode() for name, text in case["files"].items()}
        with repair.analysis_pass(reuse=True) as counts:
            repair.analyze("python", raw, case["public"])
            with self.assertRaisesRegex(ValueError, "точки входа"):
                repair.analyze("python", raw, case["public"] + [["missing", [1], 0]])
            self.assertEqual(counts, {"calls": 1, "reused": 1})

    def test_same_lessons_and_outcomes_in_both_orders(self):
        import role_transfer as lab
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), \
                patch("mixed.invoke", simulate_holdout):
            rows = lab.experiment(Path(work), "python", cost=True)
        for key in ("scale", "sum", "one", "two", "same"):
            baseline, reuse = (rows[key + suffix] for suffix in ("-guard", "-reuse"))
            for field in ("status", "trials", "changed", "next_decision", "reserved", "action"):
                self.assertEqual(baseline[field], reuse[field])
            self.assertEqual(baseline["analysis"], {"calls": 5, "reused": 0})
            self.assertEqual(reuse["analysis"], {"calls": 2, "reused": 3})
            self.assertEqual(reuse["total_ms"], sum(reuse["elapsed_ms"]) + reuse["forecast_ms"])


class EarlyExampleTest(unittest.TestCase):
    def test_only_a_distinguishing_open_example(self):
        import early_example as lab
        task = dict(lab.holdout.linked_cases("python"))["scale"]
        public = task["public"]
        probe = lab.propose("python", task["name"], task["files"], public)
        self.assertEqual(probe, dict(inputs=[12, 4, 7], single=36, pair=60))
        self.assertIsNone(lab.extend(task, probe, True))
        self.assertIsNone(lab.extend(task, probe, 42))
        extra = lab.extend(task, probe, 36)
        self.assertEqual(len(task["public"]), 2)
        self.assertEqual(extra["control"], task["control"])
        self.assertIsNone(lab.propose("python", task["name"], task["files"], extra["public"]))
        with self.assertRaises(ValueError):
            lab.extend(extra, probe, 36)
        with self.assertRaises(ValueError):
            lab.extend(dict(task, control=[["cartons", [12, 4, 7], 60]]), probe, 36)

    def test_no_guess_for_independent_arguments(self):
        import early_example as lab
        task = dict(lab.holdout.cases("python"))["sum"]
        self.assertIsNone(lab.propose("python", task["name"], task["files"], task["public"]))

    def test_crossed_replies_and_consequences(self):
        import early_example as lab
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), \
                patch("mixed.invoke", simulate_holdout):
            rows = lab.experiment(Path(work), "python")["rows"]
        for goal, right in (("scale", 36), ("sum", 60)):
            self.assertEqual(rows[goal + "-skip"]["status"], "needs_example")
            for answer, trials in ((36, 2), (60, 3)):
                early = rows[f"{goal}-early-{answer}"]
                late = rows[f"{goal}-late-{answer}"]
                self.assertEqual(early["status"], "verified" if answer == right else "control_failed")
                self.assertEqual(early["result"], late["result"])
                self.assertEqual((early["trials"], late["trials"]), (trials, 6))
                self.assertFalse(early["changed"])
                self.assertEqual((early["next_trials"], early["next_decision"]), (3, "supported"))
        self.assertEqual(rows["scale-consult-60"]["next_decision"], "refuted")
        self.assertEqual(rows["scale-consult-60"]["next_trials"], 4)

    def test_paired_cost_includes_the_following_order(self):
        import early_example as lab
        self.assertEqual(list(lab.schedule(True)),
                         [("late", 36), ("early", 36), ("early", 60), ("late", 60)])
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work, \
                    patch("mixed.checked_boundary"), patch("mixed.invoke", simulate_holdout), \
                    patch.object(lab, "perf_counter_ns", side_effect=(i * 2_000_000 for i in range(32))):
                report = lab.experiment(Path(work), language, paired_only=True)
                self.assertEqual(len(report["rows"]), 8)
                for mode, trials in (("late", 24), ("early", 10)):
                    self.assertEqual(report["costs"][mode],
                                     dict(first_ms=8, next_ms=8, trials=trials, next_trials=12))
                row = report["rows"]["sum-early-36"]
                for change in (dict(status="verified"), dict(changed=True), dict(next_decision="refuted"),
                               dict(result="changed")):
                    with self.assertRaises(RuntimeError):
                        lab.costs({**report["rows"], "sum-early-36": dict(row, **change)})
