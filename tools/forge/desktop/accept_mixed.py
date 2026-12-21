"""Приёмка на настоящем стенде. Независимые примеры, без пропуска при отказе Sandbox."""

import ast
import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest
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
        # выбор первого от выбора первого непустого. Правила ремонта этого не знают.
        visible = [[["К", "К"], "К"]]
        ask_anyway = early = observed = tried = rejected = 0
        for label, py, kt, expected, route, outcome in (
            ("correct", "l", "l", "", None, "unchanged"),
            ("hidden", "l", "r", "", None, "control_only"),
            ("both", '"?"', '"!"', "", None, "both_failed"),
            ("simple", "l", '"?"', "", "source", "passed"),
            ("conditional", 'l if l != "" else ""', '"?"', "", "observed", "passed"),
            ("fallback", 'l if l != "" else r', '"?"', "Ю", "observed", "recheck_failed"),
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
                self.change(spec_changes=dict(examples=visible + [[["x", "y"], "x"]]))
                checked = self.repair("passed" if outcome == "passed" else "mismatch")
                tried += 1
                if outcome == "recheck_failed":
                    self.assertEqual(checked["reason"], outcome)
                    self.assertEqual(checked["open"]["kotlin"], 2)
                    self.assertEqual(checked["control"]["kotlin"], 0)
                    rejected += 1
        print(f"holdout contract={ask_anyway} early={early} observed={observed} "
              f"tried={tried} rejected={rejected}", flush=True)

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


if __name__ == "__main__":
    unittest.main(verbosity=2)
