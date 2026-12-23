"""L01. Проверяем отбор и выдачу. Реальный расчёт находится в accept_mixed."""

from itertools import product
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import program_build as build
import project
import run_order


class ProgramTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.out = self.root / "out"
        self.path = self.root / "order.json"
        self.job = json.loads((project.HERE / "orders/program.json").read_bytes())
        self.archive = self.out / "result.zip"

    def submit(self, answer=None):
        self.path.write_text(json.dumps(self.job))
        return run_order.run(self.root, self.path, self.out, json.dumps(answer) if answer else None)

    def test_list_plan_requires_all_three_lengths_even_with_one_formula(self):
        self.job = json.loads((project.HERE / "orders/list.json").read_bytes())
        with patch("mixed.checked_boundary", return_value=None) as boundary:
            first = self.submit()
            q = first["question"]
            self.assertEqual((q["length"], q["inputs"], q["variants"]), ("single", [2, [5]], 1))
            self.assertEqual(self.submit([[2, [True]], -3])["status"], "rejected")
            self.assertEqual(self.submit([q["inputs"], 100])["retry"]["question"], q)
            self.assertEqual(self.submit(), first)
            next_q = self.submit([q["inputs"], -3])["question"]
            self.assertEqual(next_q["inputs"], [2, []])
            self.assertEqual(self.submit()["question"], next_q)
            boundary.assert_not_called()
            self.assertEqual(self.submit([[2, []], 2])["reason"], "awaiting_resume")
            boundary.assert_called_once()
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[58,6,-3,2]]*2 + [[77,2]]*2):
            receipt = run_order.run(self.root, self.path, self.out, resume=True)
        self.assertEqual(receipt["lengths"], dict(many=1, single=3, empty=4))
        with zipfile.ZipFile(self.archive) as z:
            self.assertIn("budget - сумма(expenses)", z.read("README.txt").decode())
            self.assertNotIn(b"91, [-7", b"".join(z.read(n) for n in z.namelist()))
            self.assertEqual(receipt, json.loads(z.read("receipt.json")))

    def test_list_all_formulas_from_an_uninformative_pair(self):
        import mixed_worker
        for size, count in ((1, 1), (2, 4), (3, 26)):
            self.assertEqual(len(build.rules(size)), count)
            for tree in build.rules(size):
                rows = [[[0] * (size-1) + [[0, 0]], 0]]
                for _ in range(run_order.MAX_QUESTIONS):
                    q = build.infer(size, rows)["question"]
                    args = q["inputs"]
                    self.assertTrue(build.valid_args(args, size, True))
                    rows.append([args, build.value(tree, args)])
                self.assertEqual(build.infer(size, rows), tree)
                self.assertEqual(set(build.lengths(rows)), {"many", "single", "empty"})
                tests = [["calculate", [100] * (size-1) + [items]]
                         for items in ([], [-5], [100] * 64, [-100, 4, -4])]
                result = mixed_worker.python_project(build.sources(tree, size, "python", True), tests)
                for (_, args), answer in zip(tests, result, strict=True):
                    self.assertTrue(build.fits(tree, args, answer))
                    self.assertFalse(build.fits(tree, args, answer + 1))

    def test_list_shape_and_private_control(self):
        self.job = json.loads((project.HERE / "orders/list.json").read_bytes())
        with patch("mixed.checked_boundary") as boundary:
            for changes in (dict(conditional=True), dict(list="budget"), dict(list=True),
                            dict(inputs=["x", "y", "z", "expenses"])):
                with self.assertRaises(ValueError):
                    build.validate(dict(self.job, **changes), [])
            for invalid in (False, 1, [True], [-101], [1.0], [[2]], [5]*65):
                with self.assertRaises(ValueError):
                    build.validate(self.job, [[[1, invalid], 1]])
            with self.assertRaises(ValueError):
                build.validate(self.job, [self.job["examples"][0]])
            first = self.submit()
            self.job["control"][0][1] += 1
            self.assertEqual(self.submit()["status"], "stale")
            self.out = self.root / "different"
            self.assertEqual(self.submit(), first)
            boundary.assert_not_called()
        self.job["examples"] += [[[2, [5]], -3], [[2, []], 2]]
        self.out = self.root / "control"
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[58,6,-3,2]]*2 + [[77,2]]*2):
            self.assertEqual(self.submit()["status"], "mismatch")
            self.assertEqual(self.submit()["status"], "closed")
        self.assertFalse((self.out / "result.zip").exists())

    def test_list_reverse_detects_incorrect_total_before_execution(self):
        self.job = json.loads((project.HERE / "orders/list.json").read_bytes())
        self.job["examples"] += [[[2, [5]], -3], [[2, []], 2]]
        with patch("program_build.sum", return_value=0, create=True), patch("mixed.checked_boundary") as boundary:
            self.assertEqual(self.submit()["reason"], "board_disagreement")
            boundary.assert_not_called()

    def test_reverse_does_not_inherit_a_wrong_decision_on_the_boundary(self):
        self.delivery()
        self.job["examples"].append([[7,7,5,49],49])
        # Намеренно ломаем выбор ветви только у прямой доски.
        with patch.object(build.Branch, "select", lambda self, args: self.base), \
                patch("mixed.checked_boundary") as boundary:
            result = self.submit()
            self.assertEqual(result["reason"], "board_disagreement")
            self.assertIn(result["row"], range(1, 6))
            boundary.assert_not_called()
        self.assertFalse(self.archive.exists())

    def test_review_only_names_rows_that_can_explain_the_whole_failure(self):
        rows = [[[1,1,1],0], [[1,2,3],0]]
        self.assertEqual(build.infer(3, rows)["review"],
                         [dict(row=1, variants=2), dict(row=2, variants=12)])
        self.assertEqual(build.infer(3, rows + [[[0,0,0],5]])["review"], [])
        # Сверка с полным подбором после удаления каждой строки по очереди.
        for conditional in (False, True):
            rules = build.rules(3, conditional)
            for x in product((-1, 1, 2), repeat=3):
                examples = rows + [[list(x), 2]]
                report = build.infer(3, examples, conditional)
                if not isinstance(report, dict) or report["reason"] != "no_rule":
                    continue
                expected = []
                for i in range(len(examples)):
                    rest = examples[:i] + examples[i+1:]
                    count = sum(all(build.value(t, a) == b for a, b in rest) for t in rules)
                    if count:
                        expected.append(dict(row=i+1, variants=count))
                self.assertEqual(report["review"], expected)

    def test_conflict_keeps_previous_answers_and_can_be_cancelled(self):
        self.delivery()
        self.job["examples"] = self.job["examples"][2:] + [[[10,5,5,50],50]]
        with patch("mixed.checked_boundary") as boundary:
            first = self.submit()["question"]
            reply = self.free_shipping(first["inputs"])
            second = self.submit(reply)
            q = second["question"]
            rejected = self.submit([q["inputs"], -1234567])
            self.assertEqual(rejected["reason"], "no_rule")
            self.assertEqual(rejected["retry"], dict(question=q, accepted=1, remaining=0))
            self.assertIn(5, [r["row"] for r in rejected["review"]])
            self.assertEqual(self.submit(), second)
            self.assertFalse((self.out / "question-3.json").exists())
            stop = run_order.run(self.root, self.path, self.out, cancel=True)
            self.assertEqual(stop["status"], "cancelled")
            saved = (self.out / "closed.json").read_text()
            self.assertEqual(json.loads(saved)["answers"], [reply])
            self.assertNotIn("-1234567", saved)
            self.assertNotIn("control", saved)
            self.assertEqual(self.submit(self.free_shipping(q["inputs"]))["status"], "closed")
            self.assertFalse(self.archive.exists())
            boundary.assert_not_called()

    def test_cancel_requires_current_pending_program(self):
        def cancel():
            return run_order.run(self.root, self.path, self.out, cancel=True)["status"]
        self.delivery()
        self.path.write_text(json.dumps(self.job))
        self.assertEqual(cancel(), "rejected")
        self.submit()
        self.job["project"] = "other"
        self.path.write_text(json.dumps(self.job))
        self.assertEqual(cancel(), "stale")
        self.assertFalse((self.out / "closed.json").exists())

    def test_missing_stand_keeps_the_last_answer_without_automatic_restart(self):
        self.delivery()
        q = self.submit()["question"]
        reply = self.free_shipping(q["inputs"])
        stopped = self.submit(reply)
        self.assertEqual(stopped, dict(status="blocked", reason="awaiting_resume", accepted=1))
        saved = self.out / "ready.json"
        self.assertEqual(json.loads(saved.read_bytes())["answers"], [reply])
        self.assertNotIn("control", saved.read_text())

        def resume():
            return run_order.run(self.root, self.path, self.out, resume=True)
        with patch("mixed.checked_boundary") as boundary:
            self.assertEqual(self.submit(), stopped)
            self.assertEqual(self.submit(reply)["status"], "rejected")
            boundary.assert_not_called()
            with patch("mixed.invoke", side_effect=[[54,51,31,60,49]]*2 + [[40,53,72]]*2) as run:
                self.assertEqual(resume()["status"], "passed")
                self.assertEqual(resume()["status"], "closed")
                self.assertEqual(run.call_count, 4)
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(json.loads(z.read("examples.json"))["examples"][-1], reply)

    def test_changed_waiting_input_and_stale_contract_cannot_resume(self):
        self.delivery()
        q = self.submit()["question"]
        self.submit(self.free_shipping(q["inputs"]))
        saved = self.out / "ready.json"
        state = json.loads(saved.read_bytes())
        state["answers"][0][0][0] += 1
        saved.write_text(json.dumps(state))
        with patch("mixed.checked_boundary") as boundary:
            self.assertEqual(run_order.run(self.root, self.path, self.out, resume=True)["status"], "rejected")
            self.job["control"][0][1] += 1
            self.path.write_text(json.dumps(self.job))
            self.assertEqual(run_order.run(self.root, self.path, self.out, resume=True)["status"], "stale")
            boundary.assert_not_called()

    def test_reverse_matches_forward_even_at_zero(self):
        for size, count in ((3, 26), (4, 266)):
            trees = build.rules(size)
            self.assertEqual(len(trees), count)
            for args in product((-2, 0, 1), repeat=size):
                for tree in trees:
                    result = build.value(tree, args)
                    self.assertTrue(build.fits(tree, args, result))
                    self.assertFalse(build.fits(tree, args, result+1))

    def test_all_rules_can_be_identified_without_control(self):
        for size in (3, 4):
            for tree in build.rules(size):
                examples = [([0]*size, 0)]
                for _ in range(run_order.MAX_QUESTIONS):
                    result = build.infer(size, examples)
                    if isinstance(result, tuple):
                        break
                    q = result["question"]
                    self.assertLess(q["worst"], q["variants"])
                    args = q["inputs"]
                    examples.append((args, build.value(tree, args)))
                self.assertEqual(build.infer(size, examples), tree)

    def test_distinguishing_question_after_restart(self):
        self.job["examples"] = self.job["examples"][:1]
        with patch("mixed.checked_boundary", return_value=None) as boundary:
            first = self.submit()
            self.assertEqual(first["reason"], "needs_example")
            self.assertEqual(self.submit(), first)
            args = first["question"]["inputs"]
            answer = args[0]*args[1]+args[2]-args[3]
            self.assertEqual(self.submit([[False, *args[1:]], answer])["reason"], "wrong_question")
            self.assertEqual(self.submit([args, True])["status"], "rejected")
            boundary.assert_not_called()
            self.assertEqual(self.submit([args, answer])["status"], "blocked")
            self.job["project"] = "changed"
            self.assertEqual(self.submit([args, answer])["status"], "stale")
        self.assertFalse(self.archive.exists())

    def test_two_questions_and_rejected_change_to_the_first_input(self):
        self.job["examples"] = [[[1,1,1,1],1]]
        first = self.submit()["question"]
        a,b,c,d = first["inputs"]
        reply = [first["inputs"], (b-a)*c+d]
        second = self.submit(reply)["question"]
        self.assertEqual(self.submit()["question"], second)
        self.assertLess(second["variants"], first["variants"])
        path = self.out / "question-2.json"
        state = json.loads(path.read_bytes())
        state["answers"][0][0] = [3,4,5,6]
        path.write_text(json.dumps(state))
        self.assertEqual(self.submit()["status"], "rejected")

    def test_control_is_not_a_source_of_questions(self):
        self.job["examples"] = self.job["examples"][:1]
        first = self.submit()
        self.out = self.root / "other"
        self.job["control"] = [[[77,88,1,2],123456789]]
        self.assertEqual(first, self.submit())
        self.assertNotIn("123456789", (self.out / "question-1.json").read_text())

    def test_three_inputs_and_repeated_operations(self):
        examples = [([5,2,7],21), ([3,1,2],4), ([8,3,4],20)]
        t = build.infer(3, examples)
        self.assertEqual(build.value(t, [9,5,8]), 32)
        src = build.sources(("*", 0, ("*", 1, 2)), 3, "python")
        self.assertEqual(src["parts.py"].count("def multiply"), 1)
        self.assertIn("multiply(a, multiply(b, c))", src["calculation.py"])

    def test_impossible_or_invalid_orders_never_reach_sandbox(self):
        with patch("mixed.checked_boundary") as boundary:
            self.job["examples"] = [[[0,0,0,0], 1]]
            self.assertEqual(self.submit()["reason"], "no_rule")
            for invalid in ([[0,0,0,101],1], [[0,0,0,0],False], [[True,0,0,0],1],
                            [[0,0,0],0], [[0,0,0,0],2**31], self.job["control"][0]):
                self.job["examples"] = [invalid]
                self.assertEqual(self.submit()["status"], "rejected")
            self.job["examples"] = [[[1,2,3,4],1]]
            self.job["inputs"][1] = "x);bad"
            self.assertEqual(self.submit()["status"], "rejected")
            boundary.assert_not_called()

    def test_project_receipt_and_private_control(self):
        seen = []
        def calculate(boundary, lang, payload, parse):
            self.assertEqual(set(payload), {"language", "program", "tests"})
            self.assertEqual(len(payload["program"]), 2)
            tests = payload["tests"]
            self.assertTrue(all(name == "calculate" for name, args in tests))
            seen.append((lang, len(tests)))
            values = [a*b+c-d for _, (a,b,c,d) in tests]
            return parse(b"ready\n"+json.dumps(values).encode())

        with patch("mixed.checked_boundary"), patch("mixed.invoke", calculate):
            report = self.submit()
            self.assertEqual(report["status"], "passed")
            self.assertEqual(self.submit()["status"], "closed")
        self.assertEqual(seen, [("python",3),("kotlin",3),("python",2),("kotlin",2)])
        with zipfile.ZipFile(self.archive) as z:
            self.assertEqual(report, json.loads(z.read("receipt.json")))
            self.assertNotIn("control", json.loads(z.read("examples.json")))
            self.assertIn("python/main.py", z.namelist())
            self.assertIn("kotlin/Main.kt", z.namelist())
            self.assertNotIn(b"17, 5, 3, 4", b"".join(z.read(n) for n in z.namelist()))
            name, files = project.selection(z.read("project.json"))
            rev = project.describe(name, files, {k:z.read(k) for k in files})[1]
            self.assertEqual(report["revision"], rev)

    def test_control_cannot_rescue_or_tune_a_failed_build(self):
        self.job["control"][0][1] = 100
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25]]*2 + [[84,0]]*2) as run:
            self.assertEqual(self.submit()["status"], "mismatch")
            self.assertEqual(self.submit()["status"], "closed")
            self.assertEqual(run.call_count, 4)
        self.assertFalse(self.archive.exists())

    def test_no_control_after_open_failure(self):
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25], [0,19,25]]) as run:
            report = self.submit()
            self.assertEqual(report["status"], "mismatch")
            self.assertNotIn("control", report)
            self.assertEqual(run.call_count, 2)
        self.assertFalse(self.archive.exists())

    def delivery(self):
        self.job = json.loads((project.HERE / "orders/conditional.json").read_bytes())

    @staticmethod
    def free_shipping(args):
        a, b, c, d = args
        return [args, a*b+c if a*b < d else a*b]

    def test_conditional_is_explicit_and_boolean(self):
        self.delivery()
        for bad in (1, "true", None, [], {}):
            self.job["conditional"] = bad
            self.assertEqual(self.submit()["status"], "rejected")
        self.job["conditional"] = False
        self.assertEqual(self.submit()["reason"], "no_rule")

    def test_branch_signatures_and_reverse_including_neutral_and_negative_values(self):
        for size, count in ((3, 72), (4, 576)):
            rules = build.rules(size, True)
            self.assertEqual(sum(isinstance(t, build.Branch) for t in rules), count)
            signatures = set()
            for tree in rules:
                outputs = []
                for args in product((-1, 0, 1, 2), repeat=size):
                    result = build.value(tree, args)
                    self.assertTrue(build.fits(tree, args, result))
                    self.assertFalse(build.fits(tree, args, result+1))
                    outputs.append(result)
                signatures.add(tuple(outputs))
            self.assertEqual(len(signatures), len(rules))

    def test_replan_covers_a_boundary_without_merging_previously_distinct_rules(self):
        self.delivery()
        rows = self.job["examples"] = [[[35,3,5,7],35], [[7,4,9,2],18], [[5,11,3,7],21]]
        before = build.infer(4, rows, True, revisit=False)["question"]
        trees = build.reconcile(4, rows, True)
        with patch("mixed.checked_boundary", return_value=None) as boundary:
            first = self.submit()["question"]
            self.assertNotEqual(first, before)
            for a in trees:
                for b in trees:
                    if build.value(a, before["inputs"]) != build.value(b, before["inputs"]):
                        self.assertNotEqual(build.value(a, first["inputs"]), build.value(b, first["inputs"]))
            tree = build.Branch(("*", 2, 3), 0, 1, "+", "<")
            def answer(q):
                return [q["inputs"], build.value(tree, q["inputs"])]
            second = self.submit(answer(first))["question"]
            self.assertEqual(self.submit()["question"], second)
            boundary.assert_not_called()
            self.assertEqual(self.submit(answer(second))["reason"], "awaiting_resume")
            boundary.assert_called_once()
            self.assertEqual(set(build.witnesses(tree, rows + [answer(first), answer(second)])),
                             set(build.GAPS.values()))

        self.out = self.root / "previous"
        with patch.object(build, "replan", side_effect=lambda *args: args[-1]):
            self.assertEqual(self.submit()["question"], before)
        self.assertEqual(self.submit()["question"], before)
        other = self.submit(answer(before))["question"]
        self.assertEqual(self.submit(answer(other))["reason"], "question_limit")

    def test_threshold_question_distinguishes_strict_and_inclusive(self):
        self.delivery()
        self.job["examples"].append([[10, 5, 0, 50], 50])
        question = self.submit()["question"]
        self.assertEqual((question["variants"], question["worst"]), (2, 1))
        a, b, c, d = args = question["inputs"]
        self.assertEqual(a*b, d)
        self.assertNotEqual(c, 0)
        for answer, cmp in ((d, "<"), (d+c, "<=")):
            rows = self.job["examples"] + [[args, answer]]
            tree = build.infer(4, rows, True)
            self.assertEqual(tree, build.Branch(("*", 0, 1), 3, 2, "+", cmp))
            py = build.sources(tree, 4, "python")["calculation.py"]
            kt = build.sources(tree, 4, "kotlin")["Calculation.kt"]
            for source in (py, kt):
                self.assertEqual(source.count("multiply(a, b)"), 1)
                self.assertIn(f"base {cmp} d", source)

    def test_unnecessary_branch_is_removed_only_with_evidence(self):
        self.delivery()
        rows = [[x, x[0]*x[1]+x[2]] for x, _ in self.job["examples"]]
        self.assertGreater(build.infer(4, rows[:1], True)["question"]["variants"], 1)
        tree = build.infer(4, rows, True)
        self.assertEqual(build.formula(tree, self.job["inputs"]), "((price * count) + shipping)")
        for lang in build.LANGUAGES:
            self.assertNotIn("if ", "".join(build.sources(tree, 4, lang).values()))

    def test_three_inputs_and_changed_roles(self):
        for op in build.OPS:
            for cmp in build.COMPARE:
                expected = build.Branch(2, 0, 1, op, cmp)
                rows = [[x, build.value(expected, x)] for x in
                        ([5,3,4], [5,3,5], [5,3,6], [8,2,7], [4,7,9], [2,0,-1])]
                self.assertEqual(build.infer(3, rows, True), expected)
        expected = build.Branch(2, 0, 1, "*", "<")
        for x in ([4,1,3], [1,3,0]):
            self.assertEqual(build.witnesses(expected, [[x, 0]]), {})

    def test_only_real_neighbours_count_and_restart_replays_both_answers(self):
        self.delivery()
        self.job["examples"] = self.job["examples"][2:] + [[[10,5,5,50],50]]
        with patch("mixed.checked_boundary", return_value=None) as boundary:
            report = self.submit()
            for gap in (-1, 1):
                q = report["question"]
                self.assertEqual(q["purpose"], "boundary")
                self.assertEqual(q["variants"], 1)
                self.assertEqual(q["gap"], gap)
                a, b, c, d = q["inputs"]
                self.assertEqual(a*b-d, gap)
                self.assertEqual(report, self.submit())
                boundary.assert_not_called()
                report = self.submit(self.free_shipping(q["inputs"]))
            self.assertEqual(report["status"], "blocked")

    def test_no_guess_after_question_limit_or_contradiction(self):
        self.delivery()
        self.job["examples"] = self.job["examples"][2:]
        with patch("mixed.checked_boundary") as boundary:
            report = self.submit()
            replies = []
            for _ in range(run_order.MAX_QUESTIONS):
                replies.append(self.free_shipping(report["question"]["inputs"]))
                report = self.submit(replies[-1])
            self.assertEqual(report["reason"], "question_limit")
            self.assertEqual(report["missing"], "above")
            state = json.loads((self.out / "closed.json").read_bytes())
            self.assertEqual(state["answers"], replies)
            self.assertNotIn("control", state)
            self.assertEqual(self.submit()["status"], "closed")
            self.assertFalse((self.out / "question-3.json").exists())
            self.out = self.root / "contradiction"
            args = self.submit()["question"]["inputs"]
            self.assertEqual(self.submit([args, -1234])["reason"], "no_rule")
            boundary.assert_not_called()

    def test_boundary_receipt_and_failed_private_control(self):
        self.delivery()
        def calculate(boundary, lang, payload, parse):
            values = [self.free_shipping(args)[1] for _, args in payload["tests"]]
            return parse(b"ready\n"+json.dumps(values).encode())

        with patch("mixed.checked_boundary"), patch("mixed.invoke", calculate):
            first = self.submit()
            reply = self.free_shipping(first["question"]["inputs"])
            report = self.submit(reply)
            self.assertTrue(report["conditional"])
            self.assertEqual(report["boundary"], dict(below=1, equal=5, above=2))
            with zipfile.ZipFile(self.archive) as z:
                self.assertEqual(report, json.loads(z.read("receipt.json")))
                self.assertEqual(json.loads(z.read("examples.json"))["examples"], self.job["examples"]+[reply])
                self.assertNotIn(b"8, 5, 4, 40", b"".join(z.read(n) for n in z.namelist()))
            self.out = self.root / "other"
            self.job["control"][0][1] = 44
            self.assertEqual(first, self.submit())
            self.assertEqual(self.submit(reply)["status"], "mismatch")
            closed = json.loads((self.out / "closed.json").read_bytes())
            self.assertEqual(closed["answers"], [reply])
            self.assertNotIn("8, 5, 4, 40", json.dumps(closed))
            self.assertFalse((self.out / "result.zip").exists())
            self.assertEqual(self.submit()["status"], "closed")

    def test_all_branches_recover_from_two_neighbours_and_two_other_rows(self):
        for size in (3, 4):
            for tree in build.rules(size, True):
                if not isinstance(tree, build.Branch):
                    continue
                rows = []
                for gap in (-1, 1):
                    args = list(build.nearby(tree, size, rows, gap))
                    rows.append([args, build.value(tree, args)])
                for args in ([7,4,9,2][:size], [5,11,3,7][:size]):
                    rows.append([args, build.value(tree, args)])
                result = build.infer(size, rows, True)
                for _ in range(run_order.MAX_QUESTIONS):
                    if not isinstance(result, dict):
                        break
                    q = result["question"]
                    if q.get("purpose") != "boundary":
                        self.assertLess(q["worst"], q["variants"])
                    args = q["inputs"]
                    self.assertTrue(build.valid_args(args, size))
                    self.assertNotIn(args, [x for x, _ in rows])
                    rows.append([args, build.value(tree, args)])
                    result = build.infer(size, rows, True)
                self.assertEqual(result, tree)
