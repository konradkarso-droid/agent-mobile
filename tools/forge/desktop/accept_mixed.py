"""Приёмка на настоящем стенде. Независимые примеры, без пропуска при отказе Sandbox."""

import ast
import json
import multiprocessing
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch

import mixed
import project
import python_inventory


class BehaviorTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        shutil.copytree(project.HERE / "example", self.root / "sample")
        self.manifest = self.root / "sample/project.json"
        self.controls = self.root / "controls.json"
        shutil.copyfile(project.HERE / "controls.json", self.controls)

    def test_hypothesis_real_observation(self):
        import hypothesis
        args = self.manifest, "contract.json", self.controls, None
        plan = hypothesis.prepare(*args)[2]
        self.assertEqual([""], plan["inputs"])
        report = hypothesis.probe(Path(os.environ["FORGE_STAND"]), *args, plan["plan"], lambda: True)
        self.assertEqual("passed", report["status"])
        for lang in ("kotlin", "python"):
            self.assertEqual("Привет, !", report["observed"][lang])
            self.assertTrue(report["candidate"]["control_passed"][lang])
        self.assertNotIn("Ёж", str(report))
        print("P04", report["status"], report["candidate"], flush=True)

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

    def repair(self, expected):
        before = project.read_snapshot(self.manifest, "contract.json")
        result = mixed.check(Path(os.environ["FORGE_STAND"]), self.manifest, "contract.json",
                             self.controls, repair=True)
        self.assertEqual(before, project.read_snapshot(self.manifest, "contract.json"))
        print(self._testMethodName, {k: v for k, v in result.items() if k != "repair"}, flush=True)
        self.assertEqual(expected, result["status"])
        if expected != "passed":
            self.assertNotIn("repair", result)
            return result
        patch = result["repair"]
        name, files, sources, spec = before
        self.assertEqual(patch["path"], spec[result["language"]]["path"])
        updated = {**sources, patch["path"]: patch["source"].encode()}
        self.assertEqual(project.describe(name, files, updated)[1], patch["revision"])
        self.assertNotEqual(patch["revision"], result["revision"])
        return result

    def test_measure_questions(self):
        # Счётчик оборачивает настоящий вызов. Сравниваем и полные отчёты с исходниками.
        for family, py, kt, output, initial, extra, control in (
            ("frame", 'def greet(s: str) -> str:\n    return s',
             'fun greet(s: String): String = "a$s"', "text",
             [[["a"], "aa"], [["aa"], "aaa"]], [[["x"], "ax"]], [[["z"], "az"]]),
            ("select", 'def greet(a: str, b: str) -> str:\n    return b',
             'fun greet(a: String, b: String): String = "?"', "text",
             [[["a", "a"], "a"]], [[["x", "y"], "y"]], [[["z", ""], ""]]),
            ("predicate", 'def greet(a: str, b: str) -> bool:\n    return False',
             'fun greet(a: String, b: String): Boolean = b != ""', "boolean",
             [[["a", "a"], True]], [[["x", "y"], True], [["", "x"], True]], [[["z", ""], False]]),
        ):
            reports = []
            for early in (False, True):
                visible = initial.copy()
                self.change(py, kt, dict(inputs=["text"] * len(visible[0][0]),
                                         output=output, examples=visible), control)
                with patch.object(mixed, "execute", wraps=mixed.execute) as calls:
                    for inputs, answer in extra:
                        if early:
                            report = self.repair("stopped")
                            self.assertEqual(report["basis"], "source")
                            self.assertNotIn("before", report)
                        else:
                            # Для исходного порядка отключаем только ранний вопрос.
                            with patch.object(mixed.mixed_repair, "early_question", return_value=None):
                                report = self.repair("stopped")
                            self.assertEqual(report["basis"], "observed")
                        self.assertEqual(report["reason"], "needs_example")
                        self.assertEqual(report["question"], dict(inputs=inputs, output=output))
                        visible.append([inputs, answer])
                        self.change(spec_changes=dict(examples=visible))
                    if early:
                        self.assertEqual(mixed.clarify(self.manifest, "contract.json")["status"], "no_question")
                        calls.assert_not_called()
                    reports.append(self.repair("passed"))
                kotlin = sum(c.args[1] == "kotlin" for c in calls.call_args_list)
                checks = sum(len(c.args[4]) for c in calls.call_args_list)
                rounds = 0 if early else len(extra)
                self.assertEqual((calls.call_count, kotlin), (4 + 2 * rounds, 2 + rounds))
                previous = sum(len(initial) + i for i in range(rounds))
                self.assertEqual(checks, 2 * (previous + 2 * len(visible) + len(control)))
                print(f"{family} early={early} launches={calls.call_count} kotlin={kotlin} checks={checks}",
                      flush=True)
            self.assertEqual(reports[0], reports[1])

    def test_decide_on_unseen_tasks(self):
        # Одинаковое начало. В отложенной проверке пустой первый аргумент отличает
        # выбор первого от выбора первого непустого. У вопроса другой вход.
        visible = [[["К", "К"], "К"]]
        ask_anyway = early = observed = extra = tried = rejected = 0
        for label, py, kt, expected, route, outcome in (
            ("correct", "l", "l", "", None, "unchanged"),
            ("hidden", "l", "r", "", None, "control_only"),
            ("both", '"?"', '"!"', "", None, "both_failed"),
            ("simple", "l", '"?"', "", "source", "passed"),
            ("conditional", 'l if l != "" else ""', '"?"', "", "observed", "passed"),
            ("fallback", 'l if l != "" else r', '"?"', "Ю", "source", "passed"),
        ):
            with self.subTest(case=label):
                self.change("def greet(l: str, r: str) -> str:\n    return " + py,
                            "fun greet(l: String, r: String): String = " + kt,
                            dict(inputs=["text", "text"], output="text", examples=visible),
                            [[["", "Ю"], expected]])
                only_spec = mixed.clarify(self.manifest, "contract.json")
                self.assertEqual(only_spec["status"], "needs_example")
                ask_anyway += 1
                with patch.object(mixed, "execute", wraps=mixed.execute) as calls:
                    result = mixed.check(Path(os.environ["FORGE_STAND"]), self.manifest,
                                         "contract.json", self.controls, repair=True)
                self.assertNotIn("repair", result)
                if route is None:
                    self.assertNotIn("question", result)
                    self.assertEqual(result["reason"], outcome)
                    self.assertEqual(calls.call_count, 2 if outcome == "both_failed" else 4)
                    continue
                self.assertEqual(result["status"], "stopped")
                self.assertEqual(result["basis"], route)
                self.assertEqual(result["question"], only_spec["question"])
                self.assertEqual(calls.call_count, 0 if route == "source" else 2)
                early += route == "source"
                observed += route == "observed"
                self.assertEqual(result["question"]["inputs"], ["x", "y"])
                clarified = visible + [[["x", "y"], "x"]]
                self.change(spec_changes=dict(examples=clarified))
                if label == "fallback":
                    with patch.object(mixed, "execute", wraps=mixed.execute) as calls:
                        more = self.repair("stopped")
                        calls.assert_not_called()
                    self.assertEqual(more["basis"], "source")
                    self.assertEqual(more["question"], dict(inputs=["", "x"], output="text", focus="empty_input"))
                    extra += 1
                    self.change(spec_changes=dict(examples=clarified + [[["", "x"], "x"]]))
                checked = self.repair(outcome)
                tried += 1
                rejected += checked["status"] != "passed"
                self.assertEqual(checked["control"]["kotlin"], 1)
                if label == "fallback":
                    self.assertIn('if (l != "") l else r', checked["repair"]["source"])
        print(f"holdout contract={ask_anyway} early={early} observed={observed} "
              f"extra={extra} tried={tried} rejected={rejected}", flush=True)

    def test_reverse_empty_choice_and_contradiction(self):
        # Второй аргумент в приоритете. В реализации Kotlin проверяется обратное условие.
        visible = [[["К", "Л"], "Л"]]
        self.change('def greet(first: str, second: str) -> str:\n    return "?"',
                    'fun greet(a: String, b: String): String = if (b == "") a else b',
                    dict(inputs=["text", "text"], output="text", examples=visible),
                    [[["Ю", ""], "Ю"], [[" ", " "], " "]])
        with patch.object(mixed, "execute", wraps=mixed.execute) as calls:
            question = self.repair("stopped")["question"]
            self.assertEqual(question, dict(inputs=["x", ""], output="text", focus="empty_input"))
            calls.assert_not_called()
        self.change(spec_changes=dict(examples=visible + [[question["inputs"], "x"]]))
        result = self.repair("passed")
        self.assertIn('return second if second != "" else first', result["repair"]["source"])
        self.assertEqual(result["control"]["python"], 2)
        # Тот же исходник при другом задании ошибается. Ответ владельца имеет приоритет.
        self.change(spec_changes=dict(examples=visible + [[question["inputs"], ""]]),
                    hidden=[[["Ю", ""], ""]])
        self.assertEqual(self.repair("stopped")["reason"], "both_failed")

    def test_measure_predicate_spelling(self):
        # Отличие между прогонами только в доступности подсказки из дерева.
        inspect = project.inspect_snapshot

        def without_comparison(*args, **kwargs):
            result = inspect(*args, **kwargs)
            result.pop("comparisons", None)
            return result

        for language, py, kt in (
            ("python", "False", "!((b)!=(a))"),
            ("kotlin", "not ((b)!=(a))", "false"),
        ):
            reports = []
            for enabled in (False, True):
                visible = [[["К", "К"], True]]
                self.change("def greet(a: str, b: str) -> bool:\n    return " + py,
                            "fun greet(a: String, b: String): Boolean = " + kt,
                            dict(inputs=["text", "text"], output="boolean", examples=visible),
                            [[["", "Й"], False], [["", ""], True]])
                with patch.object(project, "inspect_snapshot", side_effect=inspect if enabled else without_comparison), \
                        patch.object(mixed, "execute", wraps=mixed.execute) as calls:
                    question = self.repair("stopped")
                    self.assertEqual(question["basis"], "source" if enabled else "observed")
                    self.assertEqual(question["question"], dict(inputs=["x", "y"], output="boolean"))
                    self.assertEqual(calls.call_count, 0 if enabled else 2)
                    self.change(spec_changes=dict(examples=visible + [[["x", "y"], False]]))
                    reports.append(self.repair("passed"))
                kotlin = sum(c.args[1] == "kotlin" for c in calls.call_args_list)
                self.assertEqual((calls.call_count, kotlin), (4, 2) if enabled else (6, 3))
                self.assertEqual(reports[-1]["language"], language)
                print(f"comparison repair={language} tree={enabled} launches={calls.call_count} kotlin={kotlin}",
                      flush=True)
            self.assertEqual(reports[0], reports[1])

    def test_equivalent_conditions_use_one_early_question(self):
        # В обоих случаях проверяем одно правило, меняются язык и запись условия.
        for lang, py, kt in (
            ("kotlin", "((a) if not ('' == (a))\n            else (b))", '"?"'),
            ("python", '"?"', 'if(!("" != (a)))\n    (b) else (a)'),
        ):
            with self.subTest(repair=lang):
                visible = [[["Л", "П"], "Л"]]
                self.change("def greet(a: str, b: str) -> str:\n    return " + py,
                            "fun greet(a: String, b: String): String = " + kt,
                            dict(inputs=["text", "text"], output="text", examples=visible),
                            [[["", "Ю"], "Ю"], [[" ", "Ю"], " "]])
                with patch.object(mixed, "execute", wraps=mixed.execute) as calls:
                    result = self.repair("stopped")
                    self.assertEqual(result["basis"], "source")
                    self.assertEqual(result["question"], dict(inputs=["", "x"], output="text", focus="empty_input"))
                    calls.assert_not_called()
                    self.change(spec_changes=dict(examples=visible + [[["", "x"], "x"]]))
                    checked = self.repair("passed")
                    self.assertEqual(checked["language"], lang)
                    self.assertEqual(checked["control"][lang], 2)
                    self.assertEqual(calls.call_count, 4)

    def test_unseen_default_still_needs_control(self):
        # Непустая константа вместо другого аргумента вне поддерживаемой формы.
        self.change('def greet(l: str, r: str) -> str:\n    return l if l != "" else "нет"',
                    'fun greet(l: String, r: String): String = "?"',
                    dict(inputs=["text", "text"], output="text", examples=[[["К", "Л"], "К"]]),
                    [[["", "Ю"], "нет"]])
        result = self.repair("mismatch")
        self.assertEqual(result["reason"], "recheck_failed")
        self.assertEqual(result["open"]["kotlin"], 1)
        self.assertEqual(result["control"]["kotlin"], 0)

    def test_fix_python(self):
        self.change(py='def greet(name: str) -> str:\n    return "?" if name == "" else f"Привет, {name}!"')
        result = self.repair("passed")
        self.assertEqual(result["language"], "python")
        self.assertEqual(result["witness"], 2)
        self.assertEqual(result["before"]["python"], 1)
        self.assertEqual(result["control"]["python"], 2)

    def test_fix_kotlin(self):
        self.change(kt='fun greet(name: String): String = name')
        result = self.repair("passed")
        self.assertEqual(result["language"], "kotlin")
        self.assertEqual(result["control"]["kotlin"], 2)

    def test_fix_boolean(self):
        self.change("def greet(x: bool) -> bool:\n    return x",
                    "fun greet(x: Boolean): Boolean = !x",
                    dict(inputs=["boolean"], output="boolean", examples=[[[True], False]]), [[[False], True]])
        result = self.repair("passed")
        self.assertIn("return not x", result["repair"]["source"])

    def test_failed_control_blocks_output(self):
        # Открытые пары совместимы с простым шаблоном, но у задачи есть особый случай.
        self.change(py="def greet(name: str) -> str:\n    return name",
                    kt='fun greet(name: String): String = if (name == "X") "?" else "Привет, $name!"',
                    hidden=[[["X"], "?"]])
        result = self.repair("mismatch")
        self.assertEqual(result["reason"], "recheck_failed")
        self.assertEqual(result["open"]["python"], 2)
        self.assertEqual(result["control"]["python"], 0)

    def test_no_repair_from_controls(self):
        self.change(py='def greet(name: str) -> str:\n    return "?" if name == "Ёж 🦔" else f"Привет, {name}!"')
        self.assertEqual(self.repair("mismatch")["reason"], "control_only")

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

    def test_ask_before_choosing_a_side(self):
        examples = [[["a"], "aa"], [["aa"], "aaa"]]
        # Одинаковые открытые пары. Оба ответа на уточнение допустимы в разных задачах.
        for kotlin, answer, expected in (('"a$name"', "ax", "aZ"), ('"${name}a"', "xa", "Za")):
            self.change(py="def greet(name: str) -> str:\n    return name",
                        kt="fun greet(name: String): String = " + kotlin,
                        spec_changes=dict(examples=examples), hidden=[[["Z"], expected]])
            stopped = self.repair("stopped")
            self.assertEqual(stopped["reason"], "needs_example")
            self.assertEqual(stopped["question"]["inputs"], ["x"])
            clarified = examples + [[stopped["question"]["inputs"], answer]]
            self.change(spec_changes=dict(examples=clarified))
            result = self.repair("passed")
            self.assertEqual(result["control"]["python"], 1)
            self.assertEqual(result["control"]["kotlin"], 1)

    def test_same_tokens_different_behavior(self):
        # Одинаковая последовательность типов даёт один прогноз при любом выборе
        # словаря. Требуем, чтобы независимая проверка различила фактические ответы.
        good = 'def greet(name: str) -> str:\n    return f"Привет, {name}!"'
        wrong = good.replace("!", "?")
        forms = [list(python_inventory.units(ast.parse(code), code)) for code in (good, wrong)]
        self.assertTrue(forms[0])
        self.assertEqual(*forms)
        self.change(py=good)
        self.verify("passed")
        self.change(py=wrong)
        result = self.repair("passed")
        self.assertEqual(result["before"]["python"], 0)
        self.assertEqual(result["repair"]["source"], good)
        self.assertEqual(result["control"]["python"], 2)

    def test_interpolation_call(self):
        self.change(kt='fun greet(name: String): String = "${name.uppercase()}"')
        self.assertEqual(self.verify("unsupported")["language"], "kotlin")

    def test_kotlin_call(self):
        self.change(kt='fun greet(name: String): String = name.uppercase()')
        self.assertEqual(self.verify("unsupported")["language"], "kotlin")


class OrderAcceptance(unittest.TestCase):
    """Настоящая команда с чистым каталогом. Код исполняется только в Sandbox."""
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.orders = self.root / "orders"
        shutil.copytree(project.HERE / "orders", self.orders)
        self.out = self.root / "run"
        self.archive = self.out / "result.zip"

    def submit(self, order, *flags, code=0, reply=""):
        cmd = [sys.executable, "-B", str(project.HERE / "run_order.py"),
               os.environ["FORGE_STAND"], str(self.orders / order), str(self.out), *flags]
        process = subprocess.run(cmd, input=reply, capture_output=True, text=True, timeout=240)
        self.assertEqual(process.returncode, code, process.stderr + process.stdout)
        report = json.loads(process.stdout)
        print("single_order", order, report["status"], report.get("reason", "-"), flush=True)
        self.assertNotIn("repair", report)
        return report

    def check_archive(self, report):
        self.assertEqual(report["status"], "passed")
        with zipfile.ZipFile(self.archive) as z:
            expected = ["Solution.kt", "solution.py", "project.json", "contract.json", "receipt.json"]
            if "repaired" in report:
                expected.append("repair.txt")
            self.assertEqual(sorted(z.namelist()), sorted(expected))
            self.assertEqual(json.loads(z.read("receipt.json")), report)
            self.assertNotIn("examples", report["control"])
            self.assertEqual(report["control"]["kotlin"], report["control"]["total"])
            self.assertEqual(report["control"]["python"], report["control"]["total"])
            self.assertNotIn("control", json.loads(z.read("contract.json")))
            dest = self.root / "copy"
            z.extractall(dest)
        checked = project.inspect_project(dest / "project.json", "contract.json")
        self.assertEqual(checked["status"], "declarations_match")
        self.assertEqual(checked["revision"], report["revision"])
        self.assertEqual(checked["contract"]["sha256"], report["contract"])
        return dest

    def test_owner_conversation_to_program_and_repaired_copy(self):
        import alexander_session
        import stand
        from test_alexander_session import PROGRAM, REPAIR, YES

        root = Path(os.environ["FORGE_STAND"])
        db = stand.module(root / "journal.py", stand.JOURNAL_SHA).Journal(root / ".stand/journal.sqlite3")
        before = {p.name: p.read_bytes() for p in self.orders.iterdir()}
        for commands, repair in (([*PROGRAM, YES], False), ([*REPAIR, YES, "x", YES], True)):
            turns, shown = iter(commands), []
            def read(prompt):
                shown.append(prompt)
                return next(turns)
            report = alexander_session.session(root, self.orders, read, lambda: True, shown.append)
            self.assertEqual(report["status"], "passed", report)
            self.assertEqual(next(turns, None), None)
            receipt = Path(report.pop("path"))
            self.assertTrue(any("Я выполню это так" in s for s in shown))
            self.assertEqual(db.receipt(receipt.parent.name)["state"], "passed")
            with zipfile.ZipFile(receipt) as z:
                self.assertEqual(report, json.loads(z.read("receipt.json")))
                if repair:
                    self.assertTrue(any("Добавить открытый ответ" in s for s in shown))
                    self.assertEqual(report["repaired"], "kotlin")
                    self.assertIn('if (a != "") a else b', z.read("Solution.kt").decode())
                    self.assertEqual(z.read("solution.py"), before["pick.py"])
                    self.assertNotIn("Ю", z.read("repair.txt").decode())
                else:
                    self.assertIn("kotlin/Main.kt", z.namelist())
                    self.assertNotIn(b"17, 5, 3", b"".join(z.read(k) for k in z.namelist()))
            self.assertEqual({p.name: p.read_bytes() for p in self.orders.iterdir()}, before)
            print("Диалог", "ремонт" if repair else "программа", alexander_session.explain(report), flush=True)

    def test_program_from_examples_in_sandbox(self):
        path = self.orders / "program.json"
        job = json.loads(path.read_bytes())
        job["examples"] = job["examples"][:1]
        path.write_text(json.dumps(job))
        original = path.read_bytes()
        first = self.submit("program.json", code=2)
        q = first["question"]
        self.assertEqual((q["variants"], q["worst"]), (3, 1))
        a, b, c, d = q["inputs"]
        report = self.submit("program.json", "--answer", json.dumps([q["inputs"], a*b+c-d]))
        self.assertEqual(path.read_bytes(), original)
        self.assertEqual(report["status"], "passed")
        for group in ("open", "control"):
            self.assertEqual(report[group], dict(total=2, python=2, kotlin=2))
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(report, json.loads(z.read("receipt.json")))
            self.assertIn("kotlin/Main.kt", z.namelist())
            self.assertIn("python/main.py", z.namelist())
            self.assertNotIn(b"17, 5, 3, 4", b"".join(z.read(n) for n in z.namelist()))
            name, files = project.selection(z.read("project.json"))
            self.assertEqual(report["revision"], project.describe(name, files, {k:z.read(k) for k in files})[1])

    def test_cancel_pending_program(self):
        order = "conditional.json"
        self.submit(order, code=2)
        cancelled = self.submit(order, "--interactive", reply="отмена\n")
        self.assertEqual(cancelled["status"], "cancelled")
        self.assertEqual(self.submit(order, code=1)["status"], "closed")
        self.assertFalse(self.archive.exists())

    def test_program_list_in_sandbox(self):
        name = "list.json"
        original = (self.orders / name).read_bytes()
        first = self.submit(name, code=2)
        self.assertEqual(first["question"]["inputs"], [2, [5]])
        second = self.submit(name, "--answer", "[[2,[5]],-3]", code=2)
        self.assertEqual(second["question"]["inputs"], [2, []])
        self.assertFalse(self.archive.exists())
        report = self.submit(name, "--interactive", reply="2\n")
        self.assertEqual((self.orders / name).read_bytes(), original)
        self.assertEqual(report["status"], "passed")
        self.assertEqual(report["lengths"], dict(many=1, single=3, empty=4))
        self.assertEqual(report["open"], dict(total=4, python=4, kotlin=4))
        self.assertEqual(report["control"], dict(total=2, python=2, kotlin=2))
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(report, json.loads(z.read("receipt.json")))
            self.assertNotIn(b"91, [-7", b"".join(z.read(n) for n in z.namelist()))

    def test_program_threshold_in_sandbox(self):
        order = "conditional.json"
        original = (self.orders / order).read_bytes()
        first = self.submit(order, code=2)
        self.assertEqual(self.submit(order, code=2), first)
        q = first["question"]
        self.assertEqual((q["variants"], q["worst"]), (2, 1))
        a, b, c, d = q["inputs"]
        self.assertEqual(a*b, d)
        self.assertNotEqual(c, 0)
        self.assertFalse(self.archive.exists())
        conflict = self.submit(order, "--answer", json.dumps([q["inputs"], -1234567]), code=1)
        self.assertEqual(conflict["reason"], "no_rule")
        self.assertEqual(conflict["retry"]["question"], q)
        self.assertEqual(self.submit(order, code=2), first)
        self.assertFalse(self.archive.exists())
        with patch.dict(os.environ, FORGE_STAND=str(self.root / "unavailable")):
            blocked = self.submit(order, "--answer", json.dumps([q["inputs"], a*b]), code=1)
            self.assertEqual(blocked["reason"], "awaiting_resume")
        self.assertEqual(self.submit(order, code=1), blocked)
        report = self.submit(order, "--resume")
        self.assertEqual((self.orders / order).read_bytes(), original)
        self.assertEqual(report["status"], "passed")
        self.assertEqual(report["boundary"], dict(below=1, equal=5, above=2))
        self.assertEqual(report["open"], dict(total=5, python=5, kotlin=5))
        self.assertEqual(report["control"], dict(total=3, python=3, kotlin=3))
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(json.loads(z.read("receipt.json")), report)
            self.assertNotIn(b"8, 5, 4, 40", b"".join(z.read(n) for n in z.namelist()))

    def test_build_without_sources(self):
        report = self.submit("build.json")
        dest = self.check_archive(report)
        self.assertIn("fun greet", (dest / "Solution.kt").read_text())
        self.assertIn("def greet", (dest / "solution.py").read_text())
        before = self.archive.read_bytes()
        self.assertEqual(self.submit("build.json", code=1)["status"], "closed")
        self.assertEqual(self.archive.read_bytes(), before)

    def test_repair_after_restart(self):
        before = {p.name: p.read_bytes() for p in self.orders.iterdir()}
        first = self.submit("repair.json", code=2)
        self.assertEqual(first["question"]["inputs"], ["", "x"])
        self.assertFalse(self.archive.exists())
        with patch.dict(os.environ, FORGE_STAND=str(self.root / "unavailable")):
            blocked = self.submit("repair.json", "--answer", '[["","x"],"x"]', code=1)
        self.assertEqual(blocked, dict(status="blocked", reason="awaiting_resume", accepted=1))
        self.assertEqual(self.submit("repair.json", code=1), blocked)
        self.assertFalse(self.archive.exists())
        report = self.submit("repair.json", "--resume")
        dest = self.check_archive(report)
        self.assertEqual(report["repaired"], "kotlin")
        note = (dest / "repair.txt").read_text()
        self.assertIn('String = "?"', note)
        self.assertIn('if (a != "") a else b', note)
        self.assertNotIn("Ю", note)
        self.assertEqual(report["change"]["line"], 1)
        self.assertEqual(report["change"]["example"], 1)
        self.assertNotEqual(report["revision"], report["original"])
        self.assertIn('if (a != "") a else b', (dest / "Solution.kt").read_text())
        self.assertEqual((dest / "solution.py").read_bytes(), before["pick.py"])
        self.assertEqual({p.name: p.read_bytes() for p in self.orders.iterdir()}, before)

    def test_build_with_two_interactive_answers(self):
        order = dict(mode="build", project="demo", function="pick", inputs=["text", "text"], output="text",
                     examples=[[["К", "К"], "К"]], control=[[["", "Ю"], "Ю"], [["A", "B"], "A"]])
        (self.orders / "new.json").write_text(json.dumps(order))
        report = self.submit("new.json", "--interactive", reply="x\nx\n")
        dest = self.check_archive(report)
        self.assertEqual(report["open"]["total"], 3)
        self.assertNotIn("Ю", (dest / "contract.json").read_text())

    def test_same_error_blocked_by_control(self):
        path = self.orders / "build.json"
        order = json.loads(path.read_text())
        order["control"] = [[["К"], "другое"]]
        path.write_text(json.dumps(order))
        result = self.submit(path.name, code=1)
        self.assertEqual(result["status"], "mismatch")
        self.assertEqual(result["control"]["both_wrong"], 1)
        self.assertFalse(self.archive.exists())
        self.assertEqual(self.submit(path.name, code=1)["status"], "closed")


class ProjectMirrorTest(unittest.TestCase):
    def test_initiative_between_python_and_kotlin(self):
        import project_mirror
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)

            def side(language, path, name, source, control):
                folder = root / language
                folder.mkdir(exist_ok=True)
                (folder / path).write_text(source)
                part = project_mirror.Side(folder / "project.json", root / (name + ".json"),
                                           root / (name + "-control.json"), name)
                part.manifest.write_text(json.dumps(dict(project=name, languages=[language], files=[path])))
                part.tests.write_text(json.dumps([[name, [x], x + 1] for x in (3, 10)]))
                part.controls.write_text(json.dumps([[name, [control], control + 1]]))
                return part

            ref = side("python", "counter.py", "start", "def advance(x: int) -> int: return x + 1\n"
                       "def start(n: int) -> int: return advance(n)", -1)
            for expr, status in (("step(step(v))", "question"), ("v + 1", "alternative")):
                with self.subTest(expr=expr):
                    own = side("kotlin", "Counter.kt", "resume", "fun step(x: Int): Int = x + 1\n"
                               "fun resume(v: Int): Int = " + expr, -2)
                    plan = project_mirror.review(ref, own)
                    self.assertEqual(plan["status"], "planned", plan)
                    result = project_mirror.review(ref, own, confirm=plan["plan"],
                                                   stand=Path(os.environ["FORGE_STAND"]))
                    self.assertEqual(result["status"], status, result)
                    if status == "question":
                        self.assertEqual(result["initiative"], "target")
                        self.assertIn("второй раз", result["question"])
                        self.assertNotIn("target.control", result["checks"])
                    else:
                        self.assertEqual(result["initiative"], "none")
                        self.assertEqual(len(result["checks"]), 4)


class SelfCheckTest(unittest.TestCase):
    def test_linked_check_and_repair_in_sandbox(self):
        import linked_check
        import self_check
        stand = Path(os.environ["FORGE_STAND"])
        before = self_check.snapshot()
        plan = linked_check.check(exercise=True)
        report = linked_check.check(stand=stand, confirm=plan["plan"], exercise=True)
        self.assertEqual("restored", report["status"], report)
        self.assertEqual([1, 2], report["failed_before"])
        self.assertEqual([["valid_input", "int32"]], report["chains"])
        self.assertEqual(["int32", "scalar", "valid_input"], report["restored"])
        self.assertTrue(report["unchanged"])
        self.assertEqual(before, self_check.snapshot())
        print("F33 linked", report["chains"], "trials", report["trials"], flush=True)

    def test_existing_mismatch_stops_exercise_in_sandbox(self):
        import linked_check
        import self_check
        # Заменён только снимок для чтения. Оба ответа даёт настоящий стенд.
        data = self_check.snapshot()
        data["integer_ops.py"] = data["integer_ops.py"].replace(b"<= x <", b"< x <", 1)
        with patch("self_check.snapshot", return_value=data):
            plan = linked_check.check(exercise=True)
            report = linked_check.check(stand=Path(os.environ["FORGE_STAND"]),
                                        confirm=plan["plan"], exercise=True)
        self.assertEqual(dict(status="review", failed=[1], functions=["valid_input"]), report)
        print("F33 linked review", report["failed"], flush=True)

    def test_repair_own_functions_in_sandbox(self):
        import self_check
        before = self_check.snapshot()
        plan = self_check.check()
        report = self_check.check(stand=Path(os.environ["FORGE_STAND"]), confirm=plan["plan"])
        self.assertEqual("restored", report["status"], report)
        self.assertEqual(["int32", "different"], report["restored"])
        self.assertEqual([1, 6, 7], report["failed_before"])
        self.assertTrue(report["unchanged"])
        self.assertEqual(before, self_check.snapshot())
        print("F33 self-check", report["restored"], "trials", report["trials"], flush=True)


class WholeProjectTest(unittest.TestCase):
    def scenario(self, language):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            shutil.copytree(project.HERE / "expenses", root / "example")
            sample = root / "example"
            args = sample / language / "project.json", sample / "tests.json", sample / "controls.json"
            if language == "python":
                # Соседние модули должны попасть в копию, но не в подробный поиск правки.
                config = json.loads(args[0].read_text())
                for i in range(25):
                    path = f"extra{i}.py"
                    config["files"].append(path)
                    (args[0].parent / path).write_text("".join(
                        f"def extra{i}_{j}(x): return x + {j}\n" for j in range(4)))
                args[0].write_text(json.dumps(config))
            original = {p: p.read_bytes() for p in sample.rglob("*") if p.is_file()}
            plan = repair_project.repair(*args)
            answer = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                           confirm=plan["plan"], out=root)
            self.assertEqual(answer["status"], "verified", answer)
            self.assertEqual(answer["failed_before"], [1, 2, 4, 5])
            self.assertEqual(answer["focus"], {"files": 3, "functions": 3})
            if language == "python":
                self.assertEqual((answer["files"], answer["functions"]), (28, 104))
            self.assertEqual(answer["trials"], 2)
            self.assertEqual([c["chain"] for c in answer["changes"]],
                             [["payable", "subtotal"], ["payable", "qualifies"]])
            # Отдельное чтение с диска после выдачи, без повторного запуска программы.
            entries = []
            for function in ("subtotal", "qualifies"):
                view = project.zoom(args[0], function, cloud=True, stand=Path(os.environ["FORGE_STAND"]))
                entry = view["history"]["entries"][0]
                self.assertEqual(("verified", 2), (entry["outcome"], entry["edits"]))
                self.assertEqual([view["function"]["key"]], [e["key"] for e in entry["places"]])
                entries.append(entry["trial"])
            self.assertEqual(entries[0], entries[1])
            self.assertEqual(original, {p: p.read_bytes() for p in sample.rglob("*") if p.is_file()})
            with zipfile.ZipFile(root / "result.zip") as z:
                self.assertEqual(json.loads(z.read("receipt.json")), answer)
                self.assertNotIn("controls.json", z.namelist())
                for path in json.loads(args[0].read_text())["files"]:
                    content = original[args[0].parent / path]
                    if "amounts" in path.lower():
                        prefix, suffix = content.rsplit(b"a - b", 1)
                        content = prefix + b"a + b" + suffix
                    elif "limits" in path.lower():
                        content = content.replace(b"amount > limit", b"amount >= limit")
                    self.assertEqual(z.read("project/" + path), content)

    def test_early_example_cost_in_sandbox(self):
        import early_example
        lines = ["### F33 и P05 · цена уточнения в Песочнице", "",
                 "Четыре сравнения на язык. Время в миллисекундах. Меньше проб не гарантирует ускорения.", "",
                 "| Язык | Вопрос | Первые заказы, проб | мс | Следующие, проб | мс |",
                 "|---|---|---:|---:|---:|---:|"]
        for language in ("python", "kotlin"):
            report = early_example.experiment(Path(os.environ["FORGE_STAND"]), language, paired_only=True)
            print("F33 P05", language, json.dumps(report["costs"]), flush=True)
            for mode, label, expected in (("late", "Поздний", 24), ("early", "Ранний", 10)):
                cost = report["costs"][mode]
                self.assertEqual((cost["trials"], cost["next_trials"]), (expected, 12))
                lines.append(f"| {language} | {label} | {cost['trials']} | {cost['first_ms']} | "
                             f"{cost['next_trials']} | {cost['next_ms']} |")
        # Публикуем только счётчики законченного сравнения без кода и контрольных строк.
        if os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_STEP_SUMMARY"):
            with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as out:
                print("\n".join(lines), file=out)

    def test_paired_transfer_in_sandbox(self):
        import calendar
        import inspect
        import paired_transfer
        import project_lessons
        import transfer_audit as bench
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            seed = bench.workspace(Path(os.environ["FORGE_STAND"]), root / "seed")
            for source in bench.sources("python"):
                result, _ = bench.run(seed, "python", source, "teach")
                self.assertEqual(result["lesson_write"], "saved")
            book = project_lessons.Book(seed, project_lessons.scope("audit", "python"))
            before = book.access()

            def measure(name, source, public, control):
                folder = root / name
                folder.mkdir()
                paths = folder / "project.json", folder / "open.json", folder / "control.json"
                paths[0].write_text(json.dumps(dict(project=name, languages=["python"], files=list(source))))
                for path, text in source.items():
                    (folder / path).write_text(text)
                paths[1].write_text(json.dumps(public))
                paths[2].write_text(json.dumps(control))
                original = {p.name: p.read_bytes() for p in folder.iterdir()}
                options = dict(stand=seed, group="audit")
                preview = paired_transfer.audit(*paths, **options)
                report = paired_transfer.audit(*paths, **options, confirm=preview["plan"])
                self.assertEqual(book.access(), before)
                self.assertEqual(original, {p.name: p.read_bytes() for p in folder.iterdir()})
                self.assertEqual(report["status"], "measured", report)
                pair = report["transfer"]
                print("P05 paired", name, pair, flush=True)
                return pair

            # Берём функцию из установленной стандартной библиотеки CPython.
            # Убираем только строку документации и портим одно сравнение в копии.
            fn, = ast.parse(inspect.getsource(calendar.isleap)).body
            self.assertIsNotNone(ast.get_docstring(fn))
            _, result = fn.body
            self.assertIsInstance(result, ast.Return)
            fn.body = [result]
            clean = ast.unparse(fn)
            self.assertEqual(clean.count("year % 4 == 0"), 1)
            damaged = clean.replace("year % 4 == 0", "year % 4 != 0")
            def years(values):
                return [["isleap", [y], calendar.isleap(y)] for y in values]
            outside = measure("calendar_case", {"years.py": damaged}, years([2000, 1900, 2023, 2024]),
                              years([1600, 1800, 2004, 2100, 2101]))
            # Без применения урока обе стороны должны вести себя одинаково.
            # Две остановки не считаем ни выигрышем, ни проверенной выдачей.
            self.assertIn(outside["status"], (["no_progress"] * 2, ["verified"] * 2))
            self.assertEqual(outside["trials"][0], outside["trials"][1])
            self.assertEqual(outside["saved"], 0 if outside["outcome"] == "same" else None)
            self.assertIsNone(outside["open_match"])
            matched = measure("warehouse", {
                "stock.py": "def boxes(count: int, pack: int) -> int: return count // pack",
                "inventory.py": "from stock import boxes\ndef units(count: int, pack: int, loose: int) -> int:\n"
                                "    packed = boxes(count, pack)\n    return packed - loose"},
                [["units", [36,6,5], 221], ["units", [16,2,3], 35]], [["units", [12,4,2], 50]])
            self.assertEqual(matched["outcome"], "same")
            self.assertEqual(matched["trials"], [4, 3])
            self.assertTrue(matched["open_match"])

    def test_transfer_audit_in_sandbox(self):
        import transfer_audit
        for language in ("python", "kotlin"):
            with self.subTest(language=language):
                report = transfer_audit.audit(Path(os.environ["FORGE_STAND"]), language, observe=True)
                print("P05", language, json.dumps(report), flush=True)
                pairs = report["pairs"]
                self.assertEqual(len(pairs), 9 if language == "python" else 8)
                self.assertEqual(report["setup"]["trials"], 8)
                self.assertEqual(pairs["invoice"]["trials"], [4, 3])
                self.assertTrue(pairs["invoice"]["open_match"])
                self.assertEqual(pairs["direct"]["status"], ["needs_example"] * 2)
                for name in ("scale_example", "expenses", "shipping", "ledger", "linked"):
                    if name == "linked" and language == "kotlin":
                        continue
                    self.assertEqual(pairs[name]["outcome"], "same", name)
                    self.assertIsNone(pairs[name]["open_match"], name)
                for name in ("area_plus", "scale"):
                    self.assertEqual(pairs[name]["status"], ["needs_example"] * 2)
                    self.assertIsNone(pairs[name]["open_match"])
                    for reviews in pairs[name]["corrections"]:
                        self.assertEqual(reviews[0]["question"]["inputs"], [12,3,13])
                observations = report["cascade"]["observation"]
                self.assertEqual(observations["scores"], dict(hit=1, false_alarm=1, quiet=3))
                self.assertEqual([r["effect"] for r in observations["comparisons"]],
                                 ["contained", "deferred_success"])
                self.assertEqual([(r["extra_first"], r["saved_next"]) for r in observations["comparisons"]],
                                 [(1, 1), (1, 0)])
                self.assertEqual(observations["open_examples"]["scale_example"]["sensitive"], [3])
                before = report["cascade"]["without_review"]
                after = report["cascade"]["with_review"]
                self.assertEqual(report["cascade"]["passing_row"], after)
                self.assertEqual(before["status"], ["control_failed", "verified"])
                self.assertEqual(after["status"], ["needs_example", "verified"])
                self.assertTrue(before["refuted"] and before["changed"])
                self.assertFalse(after["refuted"] or after["changed"])
                self.assertEqual([before["next_decision"], after["next_decision"]], ["refuted", "supported"])
                self.assertEqual([before["trials"], after["trials"]], [[3,4], [4,3]])

    def test_cascade_recovery_in_sandbox(self):
        import cascade_recovery
        with tempfile.TemporaryDirectory() as history:
            report = cascade_recovery.experiment(Path(os.environ["FORGE_STAND"]), "python", library=Path(history))
            import compare_lessons
            import transfer_audit
            # В отдельном проекте виден совет полученной библиотеки.
            # Ни книга уроков рабочего стенда, ни ответы контроля не нужны для совета.
            root = Path(history)
            folder = transfer_audit.workspace(Path(os.environ["FORGE_STAND"]), root / "observation")
            case = transfer_audit.calculation("python", "length", [(8,4,32,64), (12,4,24,72), (20,4,3,15)])
            observed = compare_lessons.run_project(folder, folder, role="consult", group="audit",
                                                   cascade_library=root, **case)
            self.assertEqual((observed["status"], observed["trials"]), ("needs_example", 4))
            self.assertEqual(observed["cascade_advice"]["action"], "review")
            self.assertEqual(observed["cascade_advice"]["mode"], "observe")
            self.assertNotIn("lesson_write", observed)
        learning = report["learning"]
        self.assertEqual(learning["write"], "saved")
        self.assertEqual(learning["counts"], {"both": 1, "pair": 2})
        charge, length = learning["test"]["charge"], learning["test"]["length"]
        self.assertEqual(charge["advice"]["action"], "restore")
        self.assertEqual((charge["outcome"], charge["trials"]), ("same", [4, 3]))
        self.assertEqual(length["advice"]["action"], "review")
        self.assertEqual(length["status"], ["needs_example"] * 2)
        print("P05 recovery", json.dumps(report), flush=True)
        for group in report["results"].values():
            invoice = group["invoice"]
            self.assertEqual([invoice[k]["trials"] for k in ("keep", "remove", "scoped")], [4,3,3])
            self.assertEqual(invoice["scoped"]["status"], "verified")
            self.assertEqual(invoice["scoped"]["decision"], "supported")
        for task in ("scale", "area_plus"):
            self.assertEqual(report["results"]["review"][task]["scoped"]["status"], "needs_example")
        stress = report["results"]["stress"]
        self.assertEqual(stress["scale"]["scoped"]["status"], "verified")
        self.assertTrue(stress["scale"]["remove"]["refuted"])
        self.assertEqual(stress["area_plus"]["scoped"]["status"], "control_failed")

    def test_cascade_after_successful_issue(self):
        import cascade_discount
        with tempfile.TemporaryDirectory() as history:
            report = cascade_discount.experiment(Path(os.environ["FORGE_STAND"]), "python", Path(history))
        print("P05 open refutation", json.dumps(report), flush=True)
        self.assertEqual(report["advice"]["allowance"]["action"], "review")
        self.assertEqual(report["advice"]["charge"]["action"], "restore")
        result = report["test"]
        self.assertTrue(result["open_refuted"] and result["preserved"])
        for tag in ("first", "next", "late"):
            self.assertEqual(result[tag]["outcome"], "same")
            self.assertEqual(result[tag]["trials"], [4,3])
        self.assertEqual(result["next"]["decisions"], ["refuted", "supported"])

    def test_lesson_audit_in_sandbox(self):
        import lesson_audit
        report = lesson_audit.audit(Path(os.environ["FORGE_STAND"]))
        print("P05 audit", json.dumps(report), flush=True)
        pairs = report["pairs"]
        self.assertEqual(report["setup_trials"], 16)
        for name, trials in (("linked", [1, 1]), ("invoice", [4, 3]), ("extra", [3, 4]),
                             ("distinct", [3, 3]), ("later", [3, 3]), ("invoice_again", [4, 4])):
            with self.subTest(name=name):
                self.assertEqual(pairs[name]["outcome"], "same")
                self.assertEqual(pairs[name]["trials"], trials)
        self.assertIs(pairs["invoice"]["open_match"], True)
        self.assertIs(pairs["extra"]["open_match"], False)
        self.assertTrue(pairs["extra"]["refuted"])
        self.assertIsNone(pairs["distinct"]["open_match"])
        self.assertEqual(pairs["healthy"]["status"], ["no_failure"] * 2)
        self.assertEqual(pairs["outside"]["status"], ["no_progress"] * 2)
        self.assertEqual(pairs["outside"]["trials"], [5, 5])
        for name, stop, trials in (("mirror", "control_failed", 3), ("partial", "no_progress", 4)):
            self.assertEqual(pairs[name]["status"], [stop, "verified"])
            self.assertEqual(pairs[name]["trials"], [trials, 3])
            self.assertIs(pairs[name]["open_match"], True)
        lost = pairs["ambiguous"]
        self.assertEqual(lost["status"], ["verified", "control_failed"])
        self.assertEqual(lost["trials"], [3, 3])
        self.assertIs(lost["open_match"], True)
        self.assertTrue(lost["refuted"])
        for name in ("later", "invoice_again"):
            self.assertEqual(pairs[name]["decision"], "refuted")
            self.assertIsNone(pairs[name]["open_match"])

    def test_open_sources_in_sandbox(self):
        import repair_project
        stand = Path(os.environ["FORGE_STAND"])
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            (src / "amounts.py").write_text("def area(a: int, b: int) -> int: return a // b")
            (src / "app.py").write_text("from amounts import area\n"
                                        "def volume(a: int, b: int, c: int) -> int: return area(a,b) - c")
            paths = src / "project.json", root / "open.json", root / "closed.json"
            paths[0].write_text(json.dumps(dict(project="receipt", languages=["python"], files=["amounts.py", "app.py"])))
            paths[1].write_text('[["volume",[12,3,12],48],["volume",[6,2,6],18]]')
            (src / "rule.md").write_text("Пример\nvolume(12, 3, 13) → 52")
            (src / "test_area.py").write_text("raise Exception('test file is data')\n"
                                               "def test_volume():\n    assert volume(12, 3, 13) == 49")
            (src / "requirements.json").write_text('[["volume",[20,4,2],82]]')
            for label, inputs, answer in (("single", ["rule.md"], 24),
                                          ("pair", ["test_area.py", "requirements.json"], 58),
                                          ("conflict", ["rule.md", "test_area.py"], 24)):
                out = root / label
                out.mkdir()
                paths[2].write_text(json.dumps([["volume", [18, 3, 4], answer]]))
                before = {p: p.read_bytes() for p in src.iterdir()}
                plan = repair_project.repair(*paths, evidence=inputs)
                asked = []
                report = repair_project.repair(*paths, stand=stand, confirm=plan["plan"], out=out,
                                               evidence=inputs, on_question=asked.append)
                self.assertEqual(before, {p: p.read_bytes() for p in src.iterdir()})
                print("F33 evidence", label, report["status"], report["trials"], flush=True)
                if label == "conflict":
                    self.assertEqual(report["status"], "needs_example", report)
                    self.assertEqual([q["reason"] for q in asked], ["conflict"])
                    self.assertEqual(report["trials"], 4)
                    self.assertFalse((out / "result.zip").exists())
                    continue
                self.assertEqual(report["status"], "verified", report)
                self.assertEqual(asked, [])
                self.assertEqual(report["corrections"][0]["selected"], label)
                self.assertEqual(report["trials"], 6)
                with zipfile.ZipFile(out / "result.zip") as archive:
                    self.assertEqual(len(json.loads(archive.read("tests.json"))), 2 + len(inputs))
                    self.assertNotIn("project/test_area.py", archive.namelist())
                    self.assertNotIn(b"18, 3, 4", archive.read("tests.json"))

            # Вопрос и подтверждение проходят через разные локальные обработчики.
            def clarify(frame):
                self.assertEqual(frame["question"]["inputs"], [12, 3, 13])
                self.assertEqual(frame["trials"], 4)
                return dict(request=frame["request"], answer=52)

            def approve(frame):
                self.assertEqual(frame["example"], ["volume", [12, 3, 13], 52])
                return dict(request=frame["request"], confirm=frame["plan"])

            paths[2].write_text('[["volume",[18,3,4],24]]')
            options = dict(clarify=clarify, approve=approve)
            out = root / "dialogue"
            out.mkdir()
            plan = repair_project.repair(*paths, **options)
            report = repair_project.repair(*paths, stand=stand, confirm=plan["plan"], out=out, **options)
            self.assertEqual(report["status"], "verified", report)
            self.assertEqual((report["before_answer"], report["evidence_trials"], report["trials"]), (4, 2, 6))
            self.assertEqual(report["corrections"][0]["selected"], "single")
            self.assertEqual(before, {p: p.read_bytes() for p in src.iterdir()})
            print("F33 dialogue verified 4 + 2", flush=True)

    def test_dependency_evidence_in_sandbox(self):
        import repair_project
        import transfer_audit
        stand = Path(os.environ["FORGE_STAND"])
        for language, case, expected, choice in (("python", "area_plus", 36, "pair"),
                                                 ("kotlin", "scale", 4, "single")):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                src = root / "src"
                src.mkdir()
                data = dict(transfer_audit.targets(language))[case]
                files = data["files"]
                for name, text in files.items():
                    binding = "val " if language == "kotlin" else ""
                    text = text.replace("amount = drawing_base(a, b)",
                                        "first = drawing_base(a, b)\n    " + binding + "amount = first")
                    (src / name).write_text(text)
                paths = src / "project.json", root / "open.json", root / "closed.json"
                paths[0].write_text(json.dumps(dict(project=data["name"], languages=[language], files=list(files))))
                paths[1].write_text(json.dumps(data["public"]))
                paths[2].write_text(json.dumps(data["control"]))
                (src / "rule.md").write_text(f"drawing_base(12, 3) → {expected}")
                original = project.read_snapshot(paths[0])
                options = dict(evidence=["rule.md"])
                plan = repair_project.repair(*paths, **options)
                report = repair_project.repair(*paths, stand=stand, confirm=plan["plan"], out=root, **options)
                self.assertEqual(report["status"], "verified", report)
                review, = report["corrections"]
                self.assertIsNone(review["roles"])
                self.assertEqual((review["remaining"], review["function"], review["selected"]),
                                 (1, "drawing_base", choice))
                self.assertEqual((report["trials"], report["evidence_trials"]), (6, 2))
                self.assertEqual(project.read_snapshot(paths[0]), original)
                with zipfile.ZipFile(root / "result.zip") as archive:
                    self.assertEqual(json.loads(archive.read("tests.json")),
                                     data["public"] + [["drawing_base", [12,3], expected]])

    def test_one_error_can_expose_a_tie_in_sandbox(self):
        import compare_lessons
        import transfer_audit
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                case = transfer_audit.calculation(language, "drawing", [(12,3,12,48), (18,3,4,58)])
                result = compare_lessons.run_project(Path(work), Path(os.environ["FORGE_STAND"]),
                                                     role=None, language=language, **case)
                self.assertEqual(result["status"], "needs_example", result)
                review, = result["corrections"]
                self.assertEqual(review["trials"], [3, 4])
                self.assertEqual(review["question"]["inputs"], [12,3,13])
                self.assertNotIn("lesson_write", result)

    def test_open_alternatives_in_sandbox(self):
        import lesson_audit
        report = lesson_audit.audit(Path(os.environ["FORGE_STAND"]), self_correct=True)
        print("F33 alternatives", json.dumps(report), flush=True)
        pairs = report["pairs"]
        self.assertEqual(report["setup_trials"], 16)
        for name in ("ambiguous", "mirror", "later"):
            left, right = pairs[name]["corrections"]
            self.assertEqual(left, right)
            self.assertEqual(left[0]["reason"], "ambiguous")
            self.assertEqual(left[0]["trials"], [3, 4])
            self.assertEqual(pairs[name]["status"], ["needs_example"] * 2)
            answered = report["followups"][name]
            self.assertEqual(answered["outcome"], "same")
            self.assertEqual(answered["trials"], [3, 3])
            self.assertEqual(answered["corrections"][0][0]["witness"], 3)
            self.assertIsNone(pairs[name]["open_match"])
            self.assertFalse(pairs[name]["refuted"])
        for name in ("invoice", "invoice_again"):
            self.assertEqual(pairs[name]["trials"], [4, 3])
            self.assertEqual(pairs[name]["decision"], "supported")
        for name, reason, witness in (("partial", "keep_pair", 3), ("distinct", "prefer_single", 3),
                                      ("extra", "prefer_single", 1)):
            self.assertEqual(pairs[name]["corrections"], [[dict(reason=reason, witness=witness)]] * 2)
            self.assertEqual(pairs[name]["trials"], [3, 3])
        for name, row in pairs.items():
            if name in report["followups"]:
                continue
            stop = {"healthy": "no_failure", "outside": "no_progress"}.get(name)
            self.assertEqual(row["status"], [stop or "verified"] * 2, name)
            if not stop:
                self.assertEqual(row["outcome"], "same", name)
        self.assertEqual([sum(row["trials"][i] for row in pairs.values()) for i in (0, 1)], [35, 33])

    def test_project_lessons_in_sandbox(self):
        import compare_lessons
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            stand = Path(os.environ["FORGE_STAND"])

            def run(name, rows, role, kind="pair"):
                r = compare_lessons.run(root, stand, name, rows, role, kind)
                self.assertEqual("verified", r["status"], r)
                if role == "teach":
                    self.assertEqual("saved", r["lesson_write"])
                return r

            run("delivery", [(12, 3, 2), (24, 4, 3), (11, 2, 3)], "teach")
            run("price", [(10, 4, 2), (15, 2, 3), (9, 3, 1)], "teach")
            fresh = [(18, 3, 4), (20, 4, 2), (14, 2, 3)]
            before = run("invoice", fresh, None)
            after = run("invoice", fresh, "consult")
            self.assertEqual((4, 3), (before["trials"], after["trials"]))
            self.assertEqual(before["result"], after["result"])
            self.assertEqual("lesson", after["relays"][0]["reason"])
            other = run("reversed_charge", [(4, 2, -4), (5, 2, -6), (9, 3, 2)], "consult", "reverse")
            self.assertEqual((3, []), (other["trials"], other["relays"]))
            print("P05 transfer", before["trials"], after["trials"], "reverse", other["trials"], flush=True)

    def test_cloud_priority_in_sandbox(self):
        import repair_project
        stand = Path(os.environ["FORGE_STAND"])
        for board, attempts in (("A", [2, 1, 2]), ("B", [4, 3, 4])):
            with self.subTest(board=board), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                src = root / "src"
                src.mkdir()
                args = src / "project.json", root / "tests.json", root / "controls.json"
                if board == "A":
                    program = "def product(a: int, b: int) -> int: return a - b"
                    public = [["product", [3, 2], 6], ["product", [4, 2], 8]]
                    control = [["product", [5, 3], 15]]
                else:
                    # Дополнительный вызов исключает перенос по форме пары.
                    program = ("def area(a: int, b: int) -> int: return a // b\n"
                               "def identity(x: int) -> int: return x\n"
                               "def volume(a: int, b: int, c: int) -> int: return area(a, b) - identity(c)")
                    public = [["volume", [12, 3, 2], 38], ["volume", [24, 4, 3], 99], ["volume", [7, 1, 0], 7]]
                    control = [["volume", [11, 2, 3], 25]]
                args[0].write_text(json.dumps(dict(project="box", languages=["python"], files=["box.py"])))
                args[1].write_text(json.dumps(public))
                args[2].write_text(json.dumps(control))
                for i, count in enumerate(attempts):
                    if board == "A" and i == 1:
                        program = "def product(width: int, height: int) -> int:\n    total = width - height\n    return total"
                    source = "\n" * i + program
                    (src / "box.py").write_text(source)
                    out = root / str(i)
                    out.mkdir()
                    plan = repair_project.repair(*args, stand=stand)
                    r = repair_project.repair(*args, stand=stand, confirm=plan["plan"], out=out)
                    self.assertEqual("verified", r["status"], r)
                    self.assertEqual(count, r["trials"], r)
                    self.assertEqual(["cloud_" + board.lower()] if i == 1 else [],
                                     [x["reason"] for x in r["relays"]])
                    self.assertEqual(source, (src / "box.py").read_text())
                    print("F33 cloud", board, r["cloud_priority"], r["trials"], flush=True)

    def test_pair_priority_in_sandbox(self):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            (src / "area.py").write_text("def area(a: int, b: int) -> int: return a // b")
            (src / "box.py").write_text("from area import area\n"
                                        "def volume(a: int, b: int, c: int) -> int: return area(a, b) - c")
            args = src / "project.json", root / "tests.json", root / "controls.json"
            args[0].write_text(json.dumps(dict(project="box", languages=["python"], files=["area.py", "box.py"])))
            before = project.read_snapshot(args[0])
            stand = Path(os.environ["FORGE_STAND"])
            for index, (tests, control) in enumerate((
                ([[12, 3, 2], [24, 4, 3]], [11, 2, 3]),
                ([[10, 4, 2], [15, 2, 3]], [9, 3, 1]),
                ([[18, 3, 4], [20, 4, 2]], [14, 2, 3]),
            )):
                if index == 2:
                    # Оба текста изменились. Старое точное совпадение исключено.
                    for file in ("area.py", "box.py"):
                        path = src / file
                        path.write_text(path.read_text().replace("area(", "base_size(")
                                        .replace("import area", "import base_size"))
                    before = project.read_snapshot(args[0])
                out = root / str(index)
                out.mkdir()
                for path, rows in zip(args[1:], (tests, [control])):
                    path.write_text(json.dumps([["volume", [a, b, c], a*b+c] for a, b, c in rows]))
                plan = repair_project.repair(*args)
                result = repair_project.repair(*args, stand=stand, confirm=plan["plan"], out=out)
                self.assertEqual("verified", result["status"], result)
                self.assertEqual((4, 3, 3)[index], result["trials"])
                self.assertEqual((1, int(index > 0), int(index == 2)),
                                 (result["pair_trials"], result["early_pairs"], result["shape_trials"]))
                self.assertEqual(before, project.read_snapshot(args[0]))
                with zipfile.ZipFile(out / "result.zip") as z:
                    self.assertEqual(result, json.loads(z.read("receipt.json")))
                    self.assertIn(b"a * b", z.read("project/area.py"))
                    call = b"base_size" if index == 2 else b"area"
                    self.assertIn(call + b"(a, b) + c", z.read("project/box.py"))
                if index == 0:
                    # Та же задача в отдельном проекте без подтверждённой пары.
                    copy = root / "urgent"
                    shutil.copytree(src, copy)
                    request = (copy / "project.json", *args[1:])
                    urgent = repair_project.repair(*request, urgent=True)
                    fast = repair_project.repair(*request, stand=stand, confirm=urgent["plan"],
                                                 out=root, urgent=True)
                    self.assertEqual("verified", fast["status"], fast)
                    self.assertEqual((3, 0), (fast["trials"], fast["early_pairs"]))
                    self.assertEqual([dict(reason="urgent", trial=3, examples=2, matched=True)], fast["relays"])
                    self.assertEqual(result["result"], fast["result"])
                    self.assertEqual(before, project.read_snapshot(request[0]))
                    print("F33 relay", result["trials"], fast["trials"], flush=True)
                print("F33 Python trials", result["trials"], "shape", result["shape_trials"], flush=True)

    def test_skipped_duplicate_and_equivalent_calls_in_sandbox(self):
        import repair_project
        for language, path, template in (
            ("python", "counter.py", "def advance(x: int) -> int: return x + 1\n"
             "def start(n: int) -> int: return advance(n)\ndef resume(v: int) -> int: return {}"),
            ("kotlin", "Counter.kt", "fun advance(x: Int): Int = x + 1\n"
             "fun start(n: Int): Int = advance(n)\nfun resume(v: Int): Int = {}"),
        ):
            for body, action in (("v", "restore_call"), ("advance(advance(v))", "remove_repeat"), ("v + 1", None)):
                with self.subTest(language=language, body=body), tempfile.TemporaryDirectory() as work:
                    root = Path(work)
                    src = root / "src"
                    src.mkdir()
                    (src / path).write_text(template.format(body))
                    args = src / "project.json", root / "tests.json", root / "controls.json"
                    args[0].write_text(json.dumps(dict(project="counter", languages=[language], files=[path])))
                    rows = [[fn, [x], x + 1] for fn in ("resume", "start", "advance") for x in (3, 10)]
                    args[1].write_text(json.dumps(rows + [["advance", [4], 5], ["advance", [11], 12]]))
                    args[2].write_text('[["resume",[-1],0],["resume",[1],2]]')
                    plan = repair_project.repair(*args)
                    answer = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                                   confirm=plan["plan"], out=root)
                    self.assertEqual(template.format(body), (src / path).read_text())
                    if action is None:
                        self.assertEqual("no_failure", answer["status"], answer)
                        self.assertFalse((root / "result.zip").exists())
                    else:
                        self.assertEqual("verified", answer["status"], answer)
                        self.assertEqual(1, answer["trials"])
                        self.assertEqual(action, answer["changes"][0]["action"])
                        with zipfile.ZipFile(root / "result.zip") as z:
                            self.assertEqual(template.format("advance(v)"), z.read("project/" + path).decode())

    def test_mirror_operand_order_in_sandbox(self):
        import repair_project
        for language, path, source in (
            ("python", "balance.py", "def balance(total: int, paid: int) -> int: return paid - total\n"
             "def left(a: int, b: int) -> int: return a - b"),
            ("kotlin", "Balance.kt", "fun balance(total: Int, paid: Int): Int = paid - total\n"
             "fun left(a: Int, b: Int): Int = a - b"),
        ):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                src = root / "src"
                src.mkdir()
                (src / path).write_text(source)
                args = src / "project.json", root / "tests.json", root / "controls.json"
                args[0].write_text(json.dumps(dict(project="balance", languages=[language], files=[path])))
                args[1].write_text('[["balance",[11,3],8],["balance",[2,7],-5],["left",[11,3],8],["left",[2,7],-5]]')
                args[2].write_text('[["balance",[5,8],-3],["balance",[10,10],0]]')
                plan = repair_project.repair(*args)
                answer = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                               confirm=plan["plan"], out=root)
                self.assertEqual("verified", answer["status"], answer)
                self.assertEqual(1, answer["trials"])
                self.assertEqual("left", answer["changes"][0]["mirror"])
                self.assertEqual(source, (src / path).read_text())
                with zipfile.ZipFile(root / "result.zip") as z:
                    self.assertEqual(source.replace("paid - total", "total - paid"), z.read("project/" + path).decode())

    def test_nested_joins_in_sandbox(self):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            code = ("def left(a: int, b: int) -> int: return a // b\n"
                    "def right(c: int, d: int) -> int: return c // d\n"
                    "def inner(a: int, b: int, c: int, d: int) -> int: return left(a,b) // right(c,d)\n"
                    "def other(e: int, f: int) -> int: return e // f\n"
                    "def total(a: int, b: int, c: int, d: int, e: int, f: int) -> int: return inner(a,b,c,d) // other(e,f)")
            (src / "amounts.py").write_text(code)
            args = src / "project.json", root / "tests.json", root / "controls.json"
            args[0].write_text(json.dumps(dict(project="nested", languages=["python"], files=["amounts.py"])))
            args[1].write_text('[["total",[24000,2,60,3,12,2],207360000],["total",[12000,3,40,2,12,3],103680000]]')
            args[2].write_text('[["total",[144,3,2,2,4,2],13824]]')
            plan = repair_project.repair(*args)
            answer = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                           confirm=plan["plan"], out=root)
            self.assertEqual("verified", answer["status"], answer)
            self.assertEqual(11, answer["trials"])
            self.assertEqual([["inner", "total"]] * 5, [c["joins"] for c in answer["changes"]])
            self.assertEqual(code, (src / "amounts.py").read_text())
            with zipfile.ZipFile(root / "result.zip") as z:
                self.assertEqual(code.replace("//", "*"), z.read("project/amounts.py").decode())

    def test_two_branches_and_merge_in_sandbox(self):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            code = ("def left(a: int, b: int) -> int: return a // b\n"
                    "def right(c: int, d: int) -> int: return c // d\n"
                    "def total(a: int, b: int, c: int, d: int) -> int: return left(a,b) // right(c,d)")
            (src / "amounts.py").write_text(code)
            args = src / "project.json", root / "tests.json", root / "controls.json"
            args[0].write_text(json.dumps(dict(project="fork", languages=["python"], files=["amounts.py"])))
            args[1].write_text('[["total",[2400,2,60,3],864000],["total",[1200,3,40,2],288000]]')
            args[2].write_text('[["total",[144,3,2,2],1728]]')
            plan = repair_project.repair(*args)
            answer = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                           confirm=plan["plan"], out=root)
            self.assertEqual("verified", answer["status"], answer)
            self.assertEqual(7, answer["trials"])
            self.assertEqual(["total"] * 3, [c["join"] for c in answer["changes"]])
            self.assertEqual(code, (src / "amounts.py").read_text())
            with zipfile.ZipFile(root / "result.zip") as z:
                self.assertEqual(code.replace("//", "*"), z.read("project/amounts.py").decode())

    def test_three_related_changes_in_sandbox(self):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            code = ("def area(a: int, b: int) -> int: return a // b\n"
                    "def volume(a: int, b: int, c: int) -> int: return area(a, b) // c\n"
                    "def cost(a: int, b: int, c: int, d: int) -> int: return volume(a, b, c) // d")
            (src / "box.py").write_text(code)
            args = src / "project.json", root / "tests.json", root / "controls.json"
            args[0].write_text(json.dumps(dict(project="box", languages=["python"], files=["box.py"])))
            args[1].write_text('[["cost",[120,2,3,4],2880],["cost",[240,3,4,2],5760],["cost",[7,1,1,1],7]]')
            args[2].write_text('[["cost",[144,3,2,4],3456]]')
            plan = repair_project.repair(*args)
            answer = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                           confirm=plan["plan"], out=root)
            self.assertEqual("verified", answer["status"], answer)
            self.assertEqual(7, answer["trials"])
            self.assertEqual(3, len(answer["changes"]))
            self.assertEqual(code, (src / "box.py").read_text())
            with zipfile.ZipFile(root / "result.zip") as z:
                self.assertEqual(code.replace("//", "*"), z.read("project/box.py").decode())

    def test_kotlin_coordinates_in_sandbox(self):
        self.check_coordinates("kotlin", "area(a,c)")

    def test_named_coordinates_in_sandbox(self):
        for language in ("python", "kotlin"):
            with self.subTest(language=language):
                self.check_coordinates(language, "area(y=c, x=a)")

    def test_unknown_argument_rejected_in_sandbox(self):
        for language in ("python", "kotlin"):
            with self.subTest(language=language):
                self.check_coordinates(language, "area(missing=c, x=a)", rejected=True)

    def test_compound_coordinates_in_sandbox(self):
        for language in ("python", "kotlin"):
            with self.subTest(language=language):
                self.check_coordinates(language, "area(a,c)", form="fee")

    def test_two_step_coordinates_in_sandbox(self):
        for language in ("python", "kotlin"):
            for form in ("nested", "inline"):
                with self.subTest(language=language, form=form):
                    self.check_coordinates(language, "area(a,c)", form=form)

    def test_three_step_coordinates_in_sandbox(self):
        for language in ("python", "kotlin"):
            with self.subTest(language=language):
                self.check_coordinates(language, "area(a,c)", form="triple")

    def check_coordinates(self, language, call, *, rejected=False, form="direct"):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            src = root / "src"
            src.mkdir()
            right = {"direct": "b", "fee": "fee(b)", "nested": "shift(fee(b))", "inline": "(fee(b) + 2)",
                     "triple": "extra(shift(fee(b)))"}[form]
            if language == "kotlin":
                child, parent = "Area.kt", "Box.kt"
                (src / child).write_text("fun area(x: Int, y: Int): Int = x / y")
                extra = "fun fee(x: Int): Int = x * 2\n" if form != "direct" else ""
                if form in ("nested", "triple"):
                    extra += "fun shift(x: Int): Int = x + 2\n"
                if form == "triple":
                    extra += "fun extra(x: Int): Int = x + 2\n"
                (src / parent).write_text(extra + f"fun volume(a: Int, b: Int, c: Int): Int = {call} - {right}")
            else:
                child, parent = "area.py", "box.py"
                (src / child).write_text("def area(x: int, y: int) -> int: return x // y")
                extra = "def fee(x: int) -> int: return x * 2\n" if form != "direct" else ""
                if form in ("nested", "triple"):
                    extra += "def shift(x: int) -> int: return x + 2\n"
                if form == "triple":
                    extra += "def extra(x: int) -> int: return x + 2\n"
                (src / parent).write_text("from area import area\n" + extra +
                                         f"def volume(a: int, b: int, c: int) -> int: return {call} - {right}")
            paths = src / "project.json", root / "tests.json", root / "controls.json"
            paths[0].write_text(json.dumps(dict(project="box", languages=[language], files=[parent,child])))
            # Во всех формах правая ветвь на открытых входах даёт 8 и 18,
            # на независимом контроле 4. Правильное решение здесь задаёт пара.
            x, y, z, answer, trials = {"direct": (8,18,4,17,6), "fee": (4,9,2,18,8),
                                       "nested": (3,8,1,18,10), "inline": (3,8,1,18,8),
                                       "triple": (2,7,0,18,12)}[form]
            paths[1].write_text(json.dumps([["volume",[4,x,2],16],["volume",[6,y,3],36]]))
            paths[2].write_text(json.dumps([["volume",[18,z,3],58]]))
            sample = [4,x+1,2]
            original = project.read_snapshot(paths[0])

            def clarify(frame):
                self.assertEqual(frame["question"]["inputs"], sample)
                return dict(request=frame["request"], answer=answer)

            def approve(frame):
                self.assertEqual(frame["example"], ["volume",sample,answer])
                return dict(request=frame["request"], confirm=frame["plan"])

            options = dict(clarify=clarify, approve=approve)
            plan = repair_project.repair(*paths, **options)
            report = repair_project.repair(*paths, stand=Path(os.environ["FORGE_STAND"]),
                                           confirm=plan["plan"], out=root, **options)
            if rejected:
                self.assertEqual(report["status"], "unsupported", report)
                self.assertEqual(report["trials"], 0)
                self.assertFalse((root / "result.zip").exists())
                return
            self.assertEqual(report["status"], "verified", report)
            review, = report["corrections"]
            self.assertEqual(review["roles"], [0,2,1])
            self.assertEqual(review["selected"], "pair")
            self.assertEqual(report["trials"], trials)
            if form in ("nested", "inline"):
                self.assertEqual(review["steps"], [[2,0],[1,2]])
            if form == "triple":
                self.assertEqual(review["steps"], [[2,0],[1,2],[1,2]])
            self.assertEqual(project.read_snapshot(paths[0]), original)
            with zipfile.ZipFile(root / "result.zip") as archive:
                self.assertIn((call + " + " + right).encode(), archive.read("project/" + parent))
                self.assertIn(b"x * y", archive.read("project/" + child))
            print("F33", language.capitalize(), "roles 0 2 1 verified", report["trials"], call, right, flush=True)

    def test_reserved_alternative_in_sandbox(self):
        import role_transfer as lab
        stand = Path(os.environ["FORGE_STAND"])
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                folder = lab.bench.workspace(stand, Path(work) / "reserved")
                case = dict(lab.jobs(language))["one"]
                result, _ = lab.bench.run(folder, language, case, None, reserve_single=True)
                self.assertEqual(result["status"], "verified", result)
                self.assertEqual(result["trials"], 2)
                self.assertEqual(result["reserved_trial"], dict(trial=2, matched=True))

    def test_shared_dividend_in_sandbox(self):
        import repair_project
        from alexander_dialogue import Address, Conversation
        from test_alexander_dialogue import shared_files
        owner = Address("desktop", "box", "repair", "owner")
        stand = Path(os.environ["FORGE_STAND"])
        for language, answer, expected in (("python", "60", 72), ("kotlin", "36", 108)):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                paths = shared_files(root, language, expected)
                before = project.read_snapshot(paths[0])
                replies = iter((answer, "Подтверждаю"))

                def post(route, message, text):
                    self.assertIn("volume(12, 4, 7)", text)
                    self.assertTrue(chat.reply(route, message, next(replies)))

                chat = Conversation(owner, lambda who: who == owner, post)
                plan = repair_project.repair(*paths, conversation=chat)["plan"]
                result = repair_project.repair(*paths, stand=stand, out=root, conversation=chat, confirm=plan)
                self.assertEqual(result["status"], "verified", result)
                self.assertEqual((result["before_answer"], result["trials"]), (4, 6))
                self.assertEqual(before, project.read_snapshot(paths[0]))
                self.assertTrue((root / "result.zip").is_file())

    def test_alexander_dialogue_in_sandbox(self):
        import repair_project
        from alexander_dialogue import Address, Conversation
        from test_alexander_dialogue import project_files
        owner = Address("desktop", "box", "repair", "owner")
        other = Address("desktop", "box", "repair", "other")
        stand = Path(os.environ["FORGE_STAND"])
        for answer, last, status, trials, evidence in (
            ("51", "Отмена", "cancelled", 4, ()),
            ("51", "Подтверждаю", "verified", 6, ()),
            ("51", "Подтверждаю", "verified", 8, ("notes.txt",)),
            ("Без изменений", "Подтверждаю", "verified", 6, ()),
        ):
            with tempfile.TemporaryDirectory() as work:
                root = Path(work)
                paths = project_files(root)
                if evidence:
                    (paths[0].parent / evidence[0]).write_text("volume(0,1,0) = 0")
                before = project.read_snapshot(paths[0])
                unchanged = answer == "Без изменений"
                if unchanged:
                    paths[2].write_text('[["volume",[18,3,4],24]]')
                answers = iter((answer, last))

                def post(route, message, text):
                    self.assertEqual(route, owner)
                    self.assertFalse(chat.reply(other, message, "52"))
                    reply = next(answers)
                    if reply == answer:
                        self.assertIn("volume(12, 3, 12) было 48", text)
                        self.assertIn("volume(13, 3, 12)", text)
                    else:
                        self.assertIn(f"volume(13, 3, 12) = {48 if unchanged else 51}", text)
                    self.assertTrue(chat.reply(owner, message, reply))

                chat = Conversation(owner, lambda who: who == owner, post)
                plan = repair_project.repair(*paths, conversation=chat, evidence=evidence)
                report = repair_project.repair(*paths, stand=stand, out=root, conversation=chat,
                                               evidence=evidence, confirm=plan["plan"])
                self.assertEqual(report["status"], status, report)
                self.assertEqual((report["before_answer"], report["trials"]), (6 if evidence else 4, trials))
                self.assertEqual((root / "result.zip").exists(), status == "verified")
                if status == "verified":
                    self.assertEqual(report["corrections"][0]["selected"], "single" if unchanged else "pair")
                self.assertEqual(before, project.read_snapshot(paths[0]))

    def test_pair_across_files_in_sandbox(self):
        import repair_project
        projects = {
            "python": {"area.py": "def area(a: int, b: int) -> int: return a // b",
                       "box.py": "from area import area\ndef volume(a: int, b: int, c: int) -> int: return area(a, b) // c"},
            "kotlin": {"Area.kt": "fun area(a: Int, b: Int): Int = a / b",
                       "Box.kt": "fun volume(a: Int, b: Int, c: Int): Int = area(a, b) / c"},
        }
        for language, files in projects.items():
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                src = root / "src"
                src.mkdir()
                for path, code in files.items():
                    (src / path).write_text(code)
                args = src / "project.json", root / "tests.json", root / "controls.json"
                args[0].write_text(json.dumps(dict(project="box", languages=[language], files=list(files))))
                args[1].write_text('[["volume",[12,3,2],72],["volume",[24,4,3],288],["volume",[7,1,1],7]]')
                args[2].write_text('[["volume",[11,2,3],66]]')
                before = project.read_snapshot(args[0])
                plan = repair_project.repair(*args)
                result = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                               confirm=plan["plan"], out=root)
                self.assertEqual("verified", result["status"], result)
                self.assertEqual((3, 1), (result["trials"], result["pair_trials"]))
                self.assertEqual([["volume", "area"], ["volume"]], [c["chain"] for c in result["changes"]])
                self.assertEqual(before, project.read_snapshot(args[0]))
                with zipfile.ZipFile(root / "result.zip") as z:
                    for path, code in files.items():
                        expected = code.replace("//", "*").replace("/", "*")
                        self.assertEqual(expected.encode(), z.read("project/" + path))
                print("F33", language, "joint", result["trials"], flush=True)

    def test_revisit_partial_in_sandbox(self):
        self.check_revisit("    return year % 4 != 0 and (year % 100 != 0 or year % 400 == 0)\n",
                           [(2000, True), (1900, False), (2023, False), (2024, True)],
                           [(1600, True), (1800, False), (2004, True), (2100, False), (2101, False)])
        examples = [(2000, True), (2001, False), (2023, False), (2024, True)]
        controls = [(1600, True), (1800, True), (2004, True), (2100, True), (2101, False)]
        self.check_revisit("    rest = year % 4\n    return rest != 0\n", examples, controls)
        self.check_revisit("    return rest(year) != 0\n", examples, controls, dependency=True)

    def check_revisit(self, body, examples, controls, *, dependency=False):
        import repair_project
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            src = folder / "src"
            src.mkdir()
            paths = src / "project.json", folder / "tests.json", folder / "controls.json"
            source = "def check(year):\n" + body
            files = ["years.py"]
            expected_review = dict(matched=True, trial=3, returned=[1,4])
            if dependency:
                files.append("helper.py")
                source = "from helper import rest\n" + source
                (src / "helper.py").write_text("def rest(year): return year % 4\n")
                expected_review["dependency"] = ["check", "rest"]
            paths[0].write_text(json.dumps(dict(project="calendar", languages=["python"], files=files)))
            (src / "years.py").write_text(source)
            for path, years in ((paths[1], examples), (paths[2], controls)):
                path.write_text(json.dumps([["check", [year], expected] for year, expected in years]))
            plan = repair_project.repair(*paths)
            report = repair_project.repair(*paths, confirm=plan["plan"], out=folder,
                                           stand=Path(os.environ["FORGE_STAND"]))
            self.assertEqual(report["status"], "verified", report)
            self.assertEqual(report["revisit"], expected_review)
            self.assertEqual(report["trials"], 3)
            self.assertEqual((src / "years.py").read_text(), source)
            with zipfile.ZipFile(folder / "result.zip") as z:
                self.assertEqual(z.read("project/years.py").decode(), source.replace("!=", "==", 1))
                if dependency:
                    self.assertEqual(z.read("project/helper.py"), b"def rest(year): return year % 4\n")
                self.assertNotIn(b"2101", z.read("tests.json"))

    def test_same_method_in_two_classes(self):
        import repair_project
        sample = project.HERE / "shipping"
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                args = sample / language / "project.json", sample / "tests.json", sample / "controls.json"
                before = project.read_snapshot(args[0])
                plan = repair_project.repair(*args)
                result = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                               confirm=plan["plan"], out=root)
                self.assertEqual(result["status"], "verified", result)
                self.assertEqual(result["failed_before"], [1])
                self.assertEqual(result["focus"], {"files": 2, "functions": 3})
                self.assertEqual(result["trials"], 1)
                self.assertEqual(result["changes"][0]["chain"],
                                 ["free_delivery", "Shipping.eligible", "Shipping.meets"])
                self.assertEqual(before, project.read_snapshot(args[0]))
                with zipfile.ZipFile(root / "result.zip") as z:
                    for path, data in before[2].items():
                        if path.lower().startswith("delivery."):
                            data = data.replace(b"amount > ", b"amount >= ")
                        self.assertEqual(z.read("project/" + path), data)

    def test_reject_class_side_effects(self):
        import repair_project
        sample = project.HERE / "shipping"
        for language, filename, unsafe in [
                ("python", "delivery.py", "    def update(self):\n        self.limit = 0\n"),
                ("kotlin", "Delivery.kt", "class Extra(val value: Int) { init { val copy = value } }\n")]:
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                shutil.copytree(sample / language, root / "src")
                with (root / "src" / filename).open("a") as stream:
                    stream.write(unsafe)
                args = root / "src/project.json", sample / "tests.json", sample / "controls.json"
                plan = repair_project.repair(*args)
                result = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                               confirm=plan["plan"], out=root)
                self.assertEqual(result["status"], "unsupported", result)
                self.assertFalse((root / "result.zip").exists())

    def test_accounting_in_both_languages(self):
        import integer_ops
        import repair_project
        sample = project.HERE / "ledger"
        for language in ("python", "kotlin"):
            with self.subTest(language=language), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                args = sample / language / "project.json", sample / "tests.json", sample / "controls.json"
                before = project.read_snapshot(args[0])
                plan = repair_project.repair(*args)
                result = repair_project.repair(*args, stand=Path(os.environ["FORGE_STAND"]),
                                               confirm=plan["plan"], out=root)
                self.assertEqual(result["status"], "verified", result)
                self.assertEqual(result["failed_before"], [1, 3])
                self.assertEqual(result["trials"], 1)
                self.assertEqual(result["changes"][0]["chain"], ["balance", "Account.apply"])
                self.assertEqual(result["changes"][0]["operation"], integer_ops.ADD.key)
                self.assertEqual(before, project.read_snapshot(args[0]))
                with zipfile.ZipFile(root / "result.zip") as z:
                    for path, data in before[2].items():
                        self.assertEqual(z.read("project/" + path), data.replace(b"-= delta", b"+= delta"))

    def test_python_project(self):
        self.scenario("python")

    def test_kotlin_project(self):
        self.scenario("kotlin")


def _sandbox_delivery(window, delivery, cut):
    import stand
    order = stand.HERE / "order.json"
    job = stand.read_order(order)
    if window.job.task != job["id"] or window.job.revision != stand.fingerprint(order):
        raise ValueError("Подменён проверочный заказ")
    execution = window.enter(delivery, "sandbox")
    if execution is None:
        return
    boundary = mixed.checked_boundary(Path(os.environ["FORGE_STAND"]))
    if boundary is None:
        raise RuntimeError("Для проверки перезапуска нужна изоляция Sandbox")
    result = stand.check_program(boundary, job, "dadccbbxxd")
    if not result["initial"] or result["passed"] != 3:
        raise RuntimeError("Не подтверждён результат учебного заказа")
    if cut == "before":
        os._exit(31)
    window.finish(execution, result["passed"])
    if cut == "after":
        os._exit(32)


class QueueSandboxTest(unittest.TestCase):
    def deliver(self, window, delivery, cut=None):
        proc = multiprocessing.get_context("spawn").Process(
            target=_sandbox_delivery, args=(window, delivery, cut))
        proc.start()
        try:
            proc.join(45)
            self.assertEqual(proc.exitcode, {"before": 31, "after": 32, None: 0}[cut])
        finally:
            if proc.is_alive():
                proc.kill()
            proc.join()
            proc.close()

    def test_restart_at_sandbox_receipt(self):
        import queue_mirror
        import stand
        from queue_observation import Window

        path = stand.HERE / "order.json"
        key = queue_mirror.Job("D01", stand.read_order(path)["id"], stand.fingerprint(path))
        for cut, expected in (("before", "unfinished"), ("after", "match"), (None, "duplicate")):
            with self.subTest(cut=cut), tempfile.TemporaryDirectory() as work:
                window = Window.create(Path(work) / "observations.db", key)
                self.deliver(window, "one", cut)
                first = window.snapshot()
                self.assertEqual(len(first.receipts), 1)
                self.deliver(window, "one")
                self.assertEqual(window.snapshot(), first)
                if cut is None:
                    self.deliver(window, "two")
                window.close()
                finding = queue_mirror.compare(window.snapshot(), expected=3, usual="sandbox",
                                               allowed=frozenset({"sandbox"}))
                self.assertEqual(finding.status, expected)
                print("F33 restart", cut, finding.status, finding.launches, flush=True)


if __name__ == "__main__":
    unittest.main(verbosity=2)
