"""Открытый синтез и отказы. Реальный запуск обеих сторон проверяет accept_mixed."""

import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import mixed
import mixed_repair as edit
import mixed_worker
import project


class EditTest(unittest.TestCase):
    def test_only_expression(self):
        cases = [[["a"], "a!"], [[""], "!"]]
        for lang, header, expr in (("python", "def f(x: str) -> str:\r\n    return ", 'f"{x}!"'),
                                   ("kotlin", "fun f(x: String): String = ", '"${x}!"')):
            prefix = "\ufeff" + header
            src = (prefix + "x  \r\n").encode()
            actual = edit.propose(lang, "f", src, cases)
            self.assertEqual(actual, (prefix + expr + "  \r\n").encode())
            self.assertIsNone(edit.propose(lang, "f", actual, cases))
            self.assertIsNone(edit.propose(lang, "other", src, cases))

    def test_unavailable(self):
        src = b'def f(x: str) -> str:\n    return x'
        for rows in ([[["a"], "aa"]],
                     [[["x"], "?"], [[""], "!"]], [[["a", "b"], "a"]]):
            self.assertIsNone(edit.propose("python", "f", src, rows))
        for suffix in (b" # keep", b"\nprint(0)", b"; pass"):
            self.assertIsNone(edit.propose("python", "f", src + suffix, [[["x"], "x!"], [[""], "!"]]))

    def test_one_input_separates_every_placement(self):
        for repeated in ("a", "x", "ё", "👋"):
            for count in (1, 2, 5):
                pad = repeated * count
                rows = [[[x], "[" + pad + x + "]"] for x in ("", repeated, repeated * 2)]
                question = edit.frame(rows)
                self.assertIsInstance(question, edit.Question)
                self.assertNotIn(question.inputs[0], [row[0][0] for row in rows])
                for i in range(count + 1):
                    left, right = "[" + pad[:i], pad[i:] + "]"
                    answer = left + question.inputs[0] + right
                    self.assertEqual(edit.frame(rows + [[[question.inputs[0]], answer]]), (left, right))

    def test_limit_no_slot_for_question(self):
        self.assertIsNone(edit.frame([[["a" * i], "a" * (i + 1)] for i in range(16)]))

    def test_pair_rules_from_every_start(self):
        # Ожидания заданы отдельно от таблицы правил. Каждый вход по очереди первый.
        rows = [["x", "y"], ["", "x"], ["x", ""], ["x", "x"], ["", ""]]
        for expression, answers in (
            ("a", ["x", "", "x", "x", ""]),
            ("b", ["y", "x", "", "x", ""]),
            ("a == b", [False, False, False, True, True]),
            ("a != b", [True, True, True, False, False]),
            ('a == ""', [False, True, False, False, True]),
            ('a != ""', [True, False, True, True, False]),
            ('b == ""', [False, False, True, False, True]),
            ('b != ""', [True, True, False, True, False]),
        ):
            boolean = type(answers[0]) is bool
            for first in range(len(rows)):
                visible = [[rows[first], answers[first]]]
                while isinstance(question := edit.pair(visible), edit.Question):
                    row = list(question.inputs)
                    self.assertNotIn(row, [r for r, _ in visible])
                    visible.append([row, answers[rows.index(row)]])
                    self.assertLessEqual(len(visible), 3 if boolean else 2)
                for language, header in (
                    ("python", "def f(a: str, b: str) -> " + ("bool" if boolean else "str") + ":\r\n    return "),
                    ("kotlin", "fun f(a: String, b: String): " + ("Boolean" if boolean else "String") + " = "),
                ):
                    old = ("False" if language == "python" else "false") if boolean else '"?"'
                    source = (header + old + "  \r\n").encode()
                    updated = edit.propose(language, "f", source, visible)
                    self.assertEqual(updated, (header + expression + "  \r\n").encode())
                    self.assertIsNone(edit.propose(language, "f", updated, visible))
                    if language == "python":
                        mixed_worker.python_tree(updated.decode(), "f")

    def test_empty_choices_from_all_subsets(self):
        # Эталоны заданы независимо. Покрываем и случаи, когда пустота
        # различает варианты раньше, чем пара разных непустых строк.
        rows = [["x", "y"], ["", "x"], ["x", ""], ["x", "x"], ["", ""]]
        for python, kotlin, answers in (
            ("a", "a", ["x", "", "x", "x", ""]),
            ("b", "b", ["y", "x", "", "x", ""]),
            ('a if a != "" else b', 'if (a != "") a else b', ["x", "x", "x", "x", ""]),
            ('b if b != "" else a', 'if (b != "") b else a', ["y", "x", "x", "x", ""]),
        ):
            for mask in range(1, 1 << len(rows)):
                visible = [[r, answers[i]] for i, r in enumerate(rows) if mask & (1 << i)]
                start = len(visible)
                while isinstance(q := edit.pair(visible, check_empty=True), edit.Question):
                    row = list(q.inputs)
                    self.assertNotIn(row, [r for r, _ in visible])
                    visible.append([row, answers[rows.index(row)]])
                    self.assertLessEqual(len(visible) - start, 2)
                for lang, header, expr in (
                    ("python", "def f(a: str, b: str) -> str:\r\n    return ", python),
                    ("kotlin", "fun f(a: String, b: String): String = ", kotlin),
                ):
                    source = (header + '"?"  \r\n').encode()
                    updated = edit.propose(lang, "f", source, visible, check_empty=True)
                    self.assertEqual(updated, (header + expr + "  \r\n").encode())
                    if lang == "python":
                        mixed_worker.python_tree(updated.decode(), "f")

    def test_no_guess_when_room_runs_out(self):
        cases = [[[str(i), "other"], str(i)] for i in range(16)]
        self.assertEqual(edit.pair(cases), "{0}")
        self.assertIsNone(edit.pair(cases, check_empty=True))
        self.assertIsNone(edit.pair([[["a", "b"], "other"]], check_empty=True))
        self.assertEqual(edit.pair(cases[:1] + [[["", "v"], "v"]]), '{0} if {0} != "" else {1}')
        self.assertEqual(edit.pair(cases[:1] + [[["", "v"], ""]], check_empty=True), "{0}")

    def test_pair_limits_and_conflicts(self):
        src = b'def f(a: str, b: str) -> str:\n    return "?"'
        for rows in ([[["a", "b"], "c"]], [[["a", "b"], "a"], [["y", "x"], "x"]],
                     [[["a", True], "a"]], [[["a", "a"], True]],
                     [[[str(i), str(i)], str(i)] for i in range(16)]):
            self.assertIsNone(edit.propose("python", "f", src, rows))
        for bad in (src.replace(b"b: str", b"b: bool"), src.replace(b"b:", b"a:"),
                    src + b" # keep", src + b"\n    pass"):
            self.assertIsNone(edit.propose("python", "f", bad, [[["a", "b"], "a"]]))

    def test_clarify_command_without_stand(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "project"
            shutil.copytree(project.HERE / "example", root)
            path = root / "contract.json"
            spec = json.loads(path.read_bytes())
            spec["examples"] = [[["a"], "aa"], [["aa"], "aaa"]]
            path.write_text(json.dumps(spec))
            cmd = [sys.executable, "-B", str(project.HERE / "mixed.py"), "--clarify",
                   str(root / "project.json"), "--contract", path.name]
            result = json.loads(subprocess.check_output(cmd))
            self.assertEqual(result["status"], "needs_example")
            self.assertEqual(result["question"], dict(inputs=["x"], output="text"))
            for flags in (["--repair"], ["--controls", "hidden.json"]):
                self.assertEqual(subprocess.run(cmd + flags, capture_output=True).returncode, 2)
            (root / "greeting.py").write_text("")
            stale = subprocess.run(cmd, capture_output=True)
            self.assertEqual(stale.returncode, 1)
            self.assertEqual(json.loads(stale.stdout), dict(status="stale"))

    def test_preflight_has_no_access_to_controls_or_executors(self):
        manifest = project.HERE / "example/project.json"
        snapshot = project.read_snapshot(manifest, "contract.json")
        spec = snapshot[-1]
        spec.update(inputs=["text", "text"], output="boolean", examples=[[["a", "a"], True]])
        with patch("project.read_snapshot", return_value=snapshot), \
                patch("mixed.read_controls", side_effect=AssertionError), \
                patch("project.inspect_snapshot", side_effect=AssertionError), \
                patch("mixed.execute", side_effect=AssertionError):
            for expected, answer in ((["x", "y"], True), (["", "x"], True)):
                result = mixed.clarify(manifest, "contract.json")
                self.assertEqual(result["status"], "needs_example")
                self.assertEqual(result["question"], dict(inputs=expected, output="boolean"))
                self.assertNotIn("repair", result)
                spec["examples"].append([expected, answer])
            self.assertEqual(mixed.clarify(manifest, "contract.json")["status"], "no_question")
            spec["revision"] = "0" * 64
            self.assertEqual(mixed.clarify(manifest, "contract.json"), dict(status="stale"))

    def test_literals(self):
        literal = '{f()} " $x \\ \n'
        src = b'def f(x: str) -> str:\n    return x'
        proposal = edit.propose("python", "f", src, [[["X"], literal + "X"], [[""], literal]])
        mixed_worker.python_tree(proposal.decode(), "f")
        self.assertIn("{{f()}}", proposal.decode())
        self.assertIn(r"\$x", edit.template("kotlin", "x", literal, ""))

    def test_boolean(self):
        self.assertEqual(edit.propose("kotlin", "f", b"fun f(b: Boolean): Boolean = b", [[[True], False]]),
                         b"fun f(b: Boolean): Boolean = !b")
        self.assertIsNone(edit.propose("kotlin", "f", b"fun f(b: Boolean): Boolean = b",
                                       [[[True], False], [[False], False]]))


class ShapeTest(unittest.TestCase):
    def test_equivalent_conditions_and_near_misses(self):
        for lang, header in (
            ("python", "def f(l: str, r: str) -> str:\n    return "),
            ("kotlin", "fun f(l: String, r: String): String = "),
        ):
            cases = {}
            for priority, (arg, other) in enumerate((("l", "r"), ("r", "l"))):
                for equal in (True, False):
                    op = "==" if equal else "!="
                    empty = "''" if lang == "python" else '""'
                    for left, right in ((arg, empty), (empty, arg)):
                        for inverted in (True, False):
                            condition = f"(({left}){op}({right}))"
                            if inverted:
                                condition = ("not " if lang == "python" else "!") + condition
                            yes, no = (other, arg) if equal != inverted else (arg, other)
                            source = (f"(({yes}) if {condition}\n        else ({no}))" if lang == "python" else
                                      f"if({condition})\n    ({yes}) else ({no})")
                            cases[source] = priority
            self.assertEqual(len(cases), 16)
            for test, yes, no in (
                ('l != " "', "l", "r"), ('l != ""', "l", "l"), ('l == ""', "l", "r"),
                ('l == r', "r", "l"), ('l != ""', "l", '""'), ('l != ""', "l", "call(r)"),
                ('call(l) != ""', "l", "r"), ('z != ""', "l", "r"),
            ):
                source = f"{yes} if {test} else {no}" if lang == "python" else f"if ({test}) {yes} else {no}"
                cases[source] = None
            files = {str(i): (header + body).encode() for i, body in enumerate(cases)}
            with patch("project.subprocess.run", wraps=subprocess.run) as runs:
                parsed = project.inspect_language(lang, files, choices=True)
                runs.assert_called_once()
            for i, (body, expected) in enumerate(cases.items()):
                entry = parsed[str(i)]
                self.assertEqual(entry["status"], "parsed", (lang, body, entry))
                self.assertEqual(entry["functions"][0].get("priority"), expected, (lang, body))

    def test_six_comparisons(self):
        headers = dict(python="def f(a: str, b: str) -> bool:\n    return ",
                       kotlin="fun f(a: String, b: String): Boolean = ")
        rows = [["x", "y"], ["", "x"], ["x", ""], ["x", "x"], ["", ""]]
        for lang, header in headers.items():
            cases = {}
            empty = "''" if lang == "python" else '""'
            for first, second, operands, answers in (
                ("a", "b", (0, 1), "00011"),
                ("a", empty, (0, None), "01001"),
                ("b", empty, (1, None), "00101"),
            ):
                for left, right in ((first, second), (second, first)):
                    for op in ("==", "!="):
                        for invert in (True, False):
                            expr = f"(({left}){op}({right}))"
                            if invert:
                                expr = ("not " if lang == "python" else "!") + expr
                            cases[expr] = (((op == "==") != invert, *operands), answers)
            self.assertEqual(len(cases), 24)
            for expr in ('a == a', 'a == " "', 'check(a) == b', 'a != other', '"" == ""'):
                cases[expr] = (None, None)
            files = {str(i): (header + body).encode() for i, body in enumerate(cases)}
            parsed = project.inspect_language(lang, files, choices=True)
            for i, (body, (target, answers)) in enumerate(cases.items()):
                fn = parsed[str(i)]["functions"][0]
                self.assertEqual(fn.get("comparison"), target, (lang, body))
                if target is None:
                    continue
                for row, same in zip(rows, answers):
                    expected = (same == "1") == target[0]
                    spec = dict(inputs=["text", "text"], output="boolean", examples=[[row, expected]],
                                python=dict(path="python", name="f"), kotlin=dict(path="kotlin", name="f"))
                    for agree in (True, False):
                        value = str(expected == agree)
                        sources = {k: (h + (value if k == "python" else value.lower())).encode()
                                   for k, h in headers.items()}
                        sources[lang] = files[str(i)]
                        result = edit.early_question(spec, sources, comparisons={lang: target})
                        self.assertEqual(result, None if agree else edit.question(spec))

    def test_invalid_comparison_tags(self):
        raw = b"0\t1\n1\t2\tZg==\ttext,text,boolean\t"
        for tag in (b"eq:0:0", b"ne:2:empty", b"bad:0:1", b"eq:1:0:1", b"eq:0:other"):
            with self.assertRaises(ValueError):
                project.parse_results(raw + tag, ["f"], choices=True)

    def test_protocol_rejects_bad_choices(self):
        raw = b"0\t1\n1\t2\tZg==\ttext,text,text"
        for suffix in (b"", b"\tne:2:1:0", b"\teq:0:1", b"\tbad:1:0:1", b"\tne:1:1:0\t-"):
            with self.assertRaises(ValueError):
                project.parse_results(raw + suffix, ["f"], choices=True)
        self.assertNotIn("priority", project.parse_results(raw, ["f"])["f"]["functions"][0])

    def test_hint_bound_to_target_and_absent_from_public_report(self):
        name, files, sources, spec = project.read_snapshot(project.HERE / "example/project.json", "contract.json")
        sources.update({"Greeting.kt": b'fun greet(a: String, b: String): String = "?"',
                        "greeting.py": b'def greet(a: str, b: str) -> str:\n    return (a if "" != a else b)',
                        "other.py": b'def greet(a: str, b: str) -> str:\n    return b if b != "" else a'})
        files["other.py"] = "python"
        spec.update(inputs=["text", "text"], examples=[[["A", "B"], "A"]],
                    revision=project.describe(name, files, sources)[1])
        snapshot = (name, files, sources, spec)
        public = project.inspect_snapshot(*snapshot)
        with patch("project.subprocess.run", wraps=subprocess.run) as runs:
            inspection = project.inspect_snapshot(*snapshot, choices=True)
            self.assertEqual(runs.call_count, 2)
        priorities = inspection.pop("priorities")
        self.assertEqual(priorities, {"python": 0})
        self.assertEqual(inspection, public)
        self.assertEqual(edit.early_question(spec, sources, priorities), edit.Question(("", "x"), True))
        sources["greeting.py"] += b"\n"
        self.assertEqual(project.inspect_snapshot(*snapshot, choices=True)["status"], "stale")


class PlanTest(unittest.TestCase):
    def setUp(self):
        self.snapshot = project.read_snapshot(project.HERE / "example/project.json", "contract.json")
        self.spec = self.snapshot[-1]
        self.open = self.spec["examples"]
        self.all = self.open + [[["hidden"], "Привет, hidden!"]]
        self.good = [r[1] for r in self.open]
        self.bad = [self.good[0], "wrong"]

    def test_early_requires_exactly_one_open_failure(self):
        self.spec.update(inputs=["text", "text"], examples=[[["z", "z"], "z"]])
        sources = self.snapshot[2]
        for kt, py, ask in (
            ("a", "b", False), ('"?"', '"!"', False),
            ('"?"', "b", True), ("a", '""', True),
            ('"?"', 'a if a != "" else b', True),
            ('"?"', 'a if a != "" else ""', False),
            ('"?"', 'a # b', False), ('"?"', "other(a)", False),
            ('"?"', 'a\n    return b', False),
        ):
            sources["Greeting.kt"] = ("fun greet(a: String, b: String): String = " + kt).encode()
            sources["greeting.py"] = ("def greet(a: str, b: str) -> str:\n    return " + py).encode()
            parsed = project.inspect_language("python", {"f": sources["greeting.py"]}, choices=True)
            priority = parsed["f"]["functions"][0].get("priority")
            hints = {"python": priority} if priority is not None else {}
            self.assertEqual(edit.early_question(self.spec, sources, hints),
                             edit.Question(("x", "y")) if ask else None)
        self.spec["examples"].append([["x", "y"], "y"])
        self.assertIsNone(edit.early_question(self.spec, sources))

    def test_source_can_trigger_but_not_answer(self):
        self.spec.update(inputs=["text", "text"], examples=[[["A", "B"], "A"]])
        sources = self.snapshot[2]
        sources["Greeting.kt"] = b'fun greet(a: String, b: String): String = "?"'
        for body, signal in (('r if l == "" else l', True), ('l if l != "" else r', True),
                             ('l if r == "" else r', True), ('l if l != "" else ""', False),
                             ('l if l != " " else r', False), ('l', False)):
            sources["greeting.py"] = ("def greet(l: str, r: str) -> str:\n    return " + body).encode()
            parsed = project.inspect_language("python", {"f": sources["greeting.py"]}, choices=True)
            self.assertEqual("priority" in parsed["f"]["functions"][0], signal)
        # Тот же вопрос при отключённой ранней проверке. Скрытый ответ не влияет.
        sources["greeting.py"] = b'def greet(l: str, r: str) -> str:\n    return l if l != "" else r'
        expected = dict(inputs=["", "x"], output="text", focus="empty_input")
        self.assertEqual(edit.early_question(self.spec, sources, {"python": 0}).report("text"), expected)
        self.assertIsNone(edit.question(self.spec))
        for secret in ("", "x"):
            with patch("mixed.observe", return_value=dict(kotlin=["?"], python=["A"])) as observed:
                report = mixed.attempt(None, self.snapshot, self.spec["examples"] + [[["", "x"], secret]],
                                       check_empty=True)
                self.assertEqual(report["question"], expected)
                self.assertEqual(report["basis"], "observed")
                self.assertNotIn("repair", report)
                self.assertEqual(observed.call_count, 1)
                self.assertEqual(observed.call_args.args[-1], self.spec["examples"])

    def test_known_comparisons_and_constants(self):
        self.spec.update(inputs=["text", "text"], output="boolean", examples=[[["", "Z"], False]])
        sources = self.snapshot[2]
        for kt, py, ask in (("true", "left == right", True), ('l != ""', "True", True),
                            ('r == ""', "False", False), ("false", "left != right", True),
                            ("true", "not left", False)):
            sources["Greeting.kt"] = ("fun greet(l: String, r: String): Boolean = " + kt).encode()
            sources["greeting.py"] = ("def greet(left: str, right: str) -> bool:\n    return " + py).encode()
            self.assertEqual(edit.early_question(self.spec, sources) is not None, ask)

    def test_templates_are_not_executed(self):
        self.spec["examples"] = [[["a"], "aa"], [["aa"], "aaa"]]
        sources = self.snapshot[2]
        for kt, py, ask in (
            ('"a$n"', "s", True), ('"${n}a"', "s", True),
            ("n", 'f"{s}a"', True), ('"a$n"', 'f"a{s}"', False),
            ('"a$n"', 'f"{s.upper()}"', False), ('"${n.uppercase()}"', "s", False),
            ('"a$next"', 'f"a{s}"', False), (r'"a\\n$n"', 'f"a{s}"', False),
        ):
            sources["Greeting.kt"] = ("fun greet(n: String): String = " + kt).encode()
            sources["greeting.py"] = ("def greet(s: str) -> str:\n    return " + py).encode()
            self.assertEqual(edit.early_question(self.spec, sources) is not None, ask)

    def test_early_does_not_skip_boundary_or_freshness(self):
        self.spec["examples"] = [[["a"], "aa"], [["aa"], "aaa"]]
        self.snapshot[2].update({"Greeting.kt": b'fun greet(n: String): String = "a$n"',
                                 "greeting.py": b"def greet(s: str) -> str:\n    return s"})
        inspection = dict(status="declarations_match", revision="v", contract={"sha256": "h"})
        control = dict(contract="h", examples=[[["Z"], "aZ"]])
        with patch("project.read_snapshot", return_value=self.snapshot), \
                patch("project.inspect_snapshot", return_value=inspection), \
                patch("mixed.read_controls", side_effect=[control, control, {}]), \
                patch("stand.module") as boundary, patch("stand.fingerprint", return_value=mixed.stand.SEAL_SHA), \
                patch("mixed.execute", side_effect=AssertionError):
            boundary.return_value.check.return_value = "blocked"
            self.assertEqual(mixed.check(Path(), None, None, None, repair=True), dict(status="blocked"))
            boundary.return_value.check.return_value = None
            self.assertEqual(mixed.check(Path(), None, None, None, repair=True), dict(status="stale"))

    def test_question_does_not_read_control(self):
        self.spec["examples"] = [[["a"], "aa"], [["aa"], "aaa"]]
        for secret in ("ax", "xa"):
            with patch("mixed.observe", return_value=dict(kotlin=["aa", "aaa"], python=["a", "aa"])) as observe:
                result = mixed.attempt(None, self.snapshot, self.spec["examples"] + [[["x"], secret]])
                self.assertEqual(result["status"], "stopped")
                self.assertEqual(result["reason"], "needs_example")
                self.assertEqual(result["question"], dict(inputs=["x"], output="text"))
                self.assertNotIn("repair", result)
                self.assertNotIn(json.dumps(secret), json.dumps(result))
                self.assertEqual(observe.call_count, 1)
                self.assertEqual(observe.call_args.args[-1], self.spec["examples"])

    def test_both_fail(self):
        with patch("mixed.observe", return_value=dict(kotlin=self.bad, python=self.bad)), \
                patch("mixed_repair.propose") as propose:
            report = mixed.attempt(None, self.snapshot, self.all)
            self.assertEqual(report["reason"], "both_failed")
            propose.assert_not_called()
            self.assertNotIn("repair", report)

    def test_control_cannot_start_search(self):
        responses = [dict(kotlin=self.good.copy(), python=self.good.copy()),
                     dict(kotlin=["Привет, hidden!"], python=["bad"])]
        with patch("mixed.observe", side_effect=responses), patch("mixed_repair.propose") as propose:
            report = mixed.attempt(None, self.snapshot, self.all)
            self.assertEqual(report["reason"], "control_only")
            propose.assert_not_called()
            self.assertNotIn("hidden", json.dumps(report))

    def test_one_proposal_and_witness_first(self):
        self.snapshot[2]["greeting.py"] = b"def greet(name: str) -> str:\n    return name"
        replay = [self.good[1], self.good[0], "Привет, hidden!"]
        responses = [dict(kotlin=self.good, python=self.bad), dict(kotlin=replay, python=replay[:2] + ["bad"])]
        with patch("mixed.observe", side_effect=responses) as observe, \
                patch("mixed_repair.propose", wraps=edit.propose) as propose:
            report = mixed.attempt(None, self.snapshot, self.all)
            self.assertEqual(propose.call_count, 1)
            self.assertEqual(propose.call_args.args[-1], self.open)
            self.assertEqual(observe.call_args.args[-1][0], self.open[1])
            self.assertEqual(report["witness"], 2)
            self.assertEqual(report["reason"], "recheck_failed")
            self.assertNotIn("repair", report)
            self.assertNotIn("hidden", json.dumps(report))

    def test_changed_control_discards_proposal(self):
        with tempfile.TemporaryDirectory() as tmp:
            controls = Path(tmp) / "control.json"
            controls.write_bytes((project.HERE / "controls.json").read_bytes())

            def simulate(*args):
                controls.write_text("{}")
                return dict(status="passed", repair={"source": "obsolete"})

            with patch("stand.module") as boundary, patch("stand.fingerprint", return_value=mixed.stand.SEAL_SHA), \
                    patch("mixed.attempt", side_effect=simulate):
                boundary.return_value.check.return_value = None
                result = mixed.check(Path(tmp), project.HERE / "example/project.json", "contract.json",
                                     controls, repair=True)
            self.assertEqual(result, dict(status="stale"))
