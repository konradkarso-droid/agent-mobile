"""Автор и место ответа поступают из доверенного канала, не из реплики."""

from dataclasses import replace
import json
from pathlib import Path
import tempfile
from threading import Thread
import unittest
from unittest.mock import patch

from alexander_dialogue import Address, Conversation
from compare_lessons import simulate
import repair_project


def project_files(root):
    src = root / "src"
    src.mkdir()
    (src / "amounts.py").write_text("def area(a: int,b: int) -> int: return a // b")
    (src / "app.py").write_text("from amounts import area\n"
                                "def volume(a: int,b: int,c: int) -> int: return area(a,b) - c")
    paths = src / "project.json", root / "open.json", root / "closed.json"
    paths[0].write_text(json.dumps(dict(project="box", languages=["python"], files=["amounts.py","app.py"])))
    paths[1].write_text('[["volume",[12,3,12],48],["volume",[6,2,6],18]]')
    paths[2].write_text('[["volume",[18,3,4],58]]')
    return paths


class DialogueTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = root = Path(work.name)
        (root / ".stand").mkdir()
        self.paths = project_files(root)
        self.owner = Address("desktop", "chat", "thread", "author")
        self.sent = []
        self.permission = True

    def start(self, action, timeout=5):
        def post(route, message, text):
            self.sent.append((route, message, text))
            action(route, message, text)
        self.chat = Conversation(self.owner, lambda route: self.permission, post, timeout=timeout)
        self.plan = repair_project.repair(*self.paths, conversation=self.chat)["plan"]
        self.assertFalse(self.sent)

    def perform(self, result, chat=None, plan=None):
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=simulate) as run:
            report = repair_project.repair(*self.paths, conversation=chat or self.chat,
                                           confirm=plan or self.plan, stand=self.root, out=self.root)
        self.assertEqual(report["status"], result, report)
        if result != "verified":
            self.assertFalse((self.root / "result.zip").exists())
        return report, run.call_count

    def test_reply_bound_to_author_chat_thread_channel_and_prompt(self):
        def respond(route, message, text):
            self.assertEqual(route, self.owner)
            for field in ("author", "channel", "chat", "thread"):
                self.assertFalse(self.chat.reply(replace(route, **{field:"other"}), message, "отмена"))
            self.assertFalse(self.chat.reply(route, "foreign", "51"))
            if len(self.sent) == 1:
                self.assertIn("volume(13, 3, 12)", text)
                for secret in ("51", "52", "area", "18, 3, 4", self.plan):
                    self.assertNotIn(secret, text)
                for value in ("изменилось", "да", True, "подтверждаю", "2147483648", "51\nподтверждаю", "51.0"):
                    self.assertFalse(self.chat.reply(route, message, value))
                self.assertTrue(self.chat.reply(route, message, "51"))
                self.assertFalse(self.chat.reply(route, message, "52"))
            else:
                self.assertIn("volume(13, 3, 12) = 51", text)
                self.assertFalse(self.chat.reply(route, self.sent[0][1], "Подтверждаю"))
                self.assertFalse(self.chat.reply(route, message, "51"))
                self.assertTrue(self.chat.reply(route, message, "Подтверждаю"))

        self.start(respond)
        report, calls = self.perform("verified")
        self.assertEqual((len(self.sent), report["before_answer"], report["trials"], calls), (2, 4, 6, 9))
        self.assertEqual(report["corrections"][0]["selected"], "pair")
        self.assertFalse(self.chat.reply(self.owner, self.sent[1][1], "Подтверждаю"))
        self.assertTrue(self.chat.closed)
        self.assertNotIn(self.sent[0][1], json.dumps(report))

        self.assertEqual(report["cascade_forecast"], dict(risk="open_tie", at_trial=2,
                                                              outcome="matched", exposed_lesson=False))

    def test_unchanged_needs_the_same_author_confirmation_and_both_probes(self):
        self.paths[2].write_text('[["volume",[18,3,4],24]]')
        def respond(route, message, text):
            if len(self.sent) == 1:
                self.assertIn("volume(12, 3, 12) было 48", text)
                self.assertIn("volume(13, 3, 12)", text)
                self.assertNotIn("51", text)
                self.assertFalse(self.chat.reply(replace(route, author="other"), message, "без изменений"))
                self.assertTrue(self.chat.reply(route, message, "Без изменений"))
            else:
                self.assertIn("volume(13, 3, 12) = 48", text)
                self.assertFalse(self.chat.reply(route, message, "без изменений"))
                self.assertTrue(self.chat.reply(route, message, "Подтверждаю"))

        self.start(respond)
        report, calls = self.perform("verified")
        self.assertEqual(("single", 2, 6, 9), (report["corrections"][0]["selected"],
                         report["evidence_trials"], report["trials"], calls))

    def test_changed_alone_is_not_an_example_and_a_third_number_can_refute_both(self):
        def respond(route, message, text):
            if len(self.sent) == 1:
                self.assertFalse(self.chat.reply(route, message, "изменилось"))
                self.assertTrue(self.chat.reply(route, message, "50"))
            else:
                self.assertIn("volume(13, 3, 12) = 50", text)
                self.assertTrue(self.chat.reply(route, message, "Подтверждаю"))
        self.start(respond)
        report, _ = self.perform("needs_example")
        self.assertEqual("neither", report["agent_question"]["reason"])
        self.assertEqual(0, report["corrections"][0]["remaining"])

    def test_no_observation_does_not_confirm_a_version(self):
        self.start(lambda route, ticket, text: self.chat.reply(route, ticket, "отмена"))
        report, _ = self.perform("cancelled")
        self.assertEqual(2, report["corrections"][0]["remaining"])
        self.assertNotIn("cascade_forecast", report)
        self.assertNotIn("selected", report["corrections"][0])

    def test_plan_cannot_cross_conversations_or_plain_dialogue(self):
        self.start(lambda *a: self.fail())
        other = Conversation(replace(self.owner, author="other"), lambda r: True, lambda *a: self.fail())
        self.assertEqual(self.perform("stale", chat=other)[1], 0)
        plan = repair_project.repair(*self.paths, clarify=lambda f: None, approve=lambda f: None)["plan"]
        self.assertEqual(self.perform("stale", plan=plan)[1], 0)
        self.permission = False
        self.assertEqual(self.perform("revoked")[1], 0)

    def test_cancel_first_or_second_turn_keeps_sources_and_memory(self):
        original = {p:p.read_bytes() for p in self.paths[0].parent.iterdir()}
        for count in (1, 2):
            self.sent.clear()
            def respond(route, message, text):
                self.chat.reply(route, message, "Отмена" if len(self.sent) == count else "49")
            self.start(respond)
            report, calls = self.perform("cancelled")
            self.assertEqual((report["trials"], calls, len(self.sent)), (4, 5, count))
            self.assertEqual(self.perform("cancelled")[1], 0)
            self.assertEqual(original, {p:p.read_bytes() for p in self.paths[0].parent.iterdir()})
            self.assertEqual(list((self.root / ".stand").iterdir()), [])

    def test_revocation_and_disconnection_during_wait(self):
        def revoke(route, message, text):
            self.permission = False
            self.assertFalse(self.chat.reply(route, message, "49"))
        self.start(revoke)
        self.assertEqual(self.perform("revoked")[1], 5)
        self.permission = True
        self.sent.clear()
        self.start(lambda *args: Thread(target=self.chat.close).start())
        self.assertEqual(self.perform("cancelled")[1], 5)

    def test_expired_reply_and_wrong_author_cannot_resume(self):
        self.start(lambda *args: None, timeout=0.01)
        self.assertEqual(self.perform("cancelled")[1], 5)
        self.assertFalse(self.chat.reply(self.owner, self.sent[0][1], "49"))

    def test_source_change_after_answer_prevents_approval(self):
        def respond(route, message, text):
            self.paths[1].write_text(self.paths[1].read_text().replace("48","47"))
            self.chat.reply(route, message, "49")
        self.start(respond)
        self.assertEqual(self.perform("stale")[1], 5)
        self.assertEqual(len(self.sent), 1)

    def test_only_confirmed_address_gets_an_offer_and_no_reply_crosses_sessions(self):
        def reply(route, message, text):
            if len(self.sent) == 1:
                return self.chat.reply(route, message, "отмена")
            self.assertFalse(self.chat.reply(route, self.sent[0][1], "49"))
            self.assertTrue(self.chat.reply(route, message, "отмена"))
        self.start(reply)
        self.perform("cancelled")
        other = Conversation(self.owner, lambda r: True, self.chat.post)
        self.chat = other
        self.perform("cancelled")
        self.assertNotEqual(self.sent[0][1], self.sent[1][1])

    def test_missing_address_or_untrusted_pipe_does_not_open_a_conversation(self):
        import alexander_dialogue
        with self.assertRaises(ValueError):
            replace(self.owner, author=" ")
        with patch("os.isatty", return_value=False), self.assertRaises(ValueError):
            alexander_dialogue.terminal()


class ForecastTest(unittest.TestCase):
    def test_change_only_separates_when_one_side_stays_equal(self):
        from cascade_observer import change_probe
        from itertools import permutations
        count = 0
        for a in range(1, 37):
            for b in range(2, 9):
                divisor = a // b - 1
                if divisor <= 0 or a * b % divisor:
                    continue
                count += 1
                c = a * b // divisor
                anchor = a * b + c
                for roles in permutations(range(3)):
                    args = [0] * 3
                    for i, v in zip(roles, (a, b, c)):
                        args[i] = v
                    probe = change_probe("cost", [["cost", args, anchor]], roles)
                    self.assertEqual((args, anchor), (probe["reference"], probe["unchanged"]))
                    x, y, z = [probe["inputs"][i] for i in roles]
                    self.assertEqual((x // y * z, x * y + z),
                                     (probe["predicted_single"], probe["predicted_pair"]))
                    self.assertNotEqual(x // y * z == anchor, x * y + z == anchor)
        self.assertEqual(103, count)

    def test_integer_boundaries_do_not_authorise_cancellation(self):
        from cascade_observer import change_probe, predictions
        for args in ((1, 0, 0), (-1, 3, 5), (1, -3, 5), (True, 1, 1), (2**30, 2, -1)):
            self.assertIsNone(predictions(*args))
        for args, anchor in (([2, 1, 2], 4), ([12, 3, 12], 49), ([1, 0, 1], 0)):
            self.assertIsNone(change_probe("cost", [["cost", args, anchor]], (0, 1, 2)))
        self.assertIsNone(change_probe("cost", [["cost", [12,3,12], 48]], (0, 0, 2)))
        # При c = 0 умножение стирает разницу двух частных. Делить на c нельзя.
        self.assertEqual(0, change_probe("cost", [["cost", [0,1,0], 0]], (0,1,2))["unchanged"])
        self.assertIsNone(change_probe("cost", [["cost", [12,3,12], 48], ["cost", [13,3,12], 51]], (0,1,2)))

    def test_forecast_precedes_both_trials_and_does_not_depend_on_the_control(self):
        import compare_lessons
        with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", simulate):
            root = Path(work)
            (root / ".stand").mkdir()
            for i in range(2):
                taught = compare_lessons.run(root, root, f"source{i}",
                    [(12+i, 3, 2), (24+i, 4, 3), (11+i, 2, 3)], "teach")
                self.assertEqual("saved", taught["lesson_write"])
            book, = (root / ".stand").glob("forge-lessons-*.json")
            original = book.read_bytes()
            paths = project_files(root)
            for hidden in (58, 24):
                paths[2].write_text(json.dumps([["volume", [18, 3, 4], hidden]]))
                plan = repair_project.repair(*paths, consult=root.name)
                report = repair_project.repair(*paths, stand=root, consult=root.name, confirm=plan["plan"], out=root)
                self.assertEqual("needs_example", report["status"])
                self.assertEqual(dict(risk="open_tie", outcome="matched", at_trial=2, exposed_lesson=True),
                                 report["cascade_forecast"])
                self.assertEqual([3, 4], report["corrections"][0]["trials"])
                self.assertEqual(original, book.read_bytes())
            later = compare_lessons.run(root, root, "nextcase", [(18,3,4), (20,4,2), (14,2,3)], "consult")
            self.assertEqual("supported", later["lesson_decision"])


def shared_files(root, language, expected):
    paths = project_files(root)
    src = paths[0].parent
    if language == "python":
        (src / "app.py").write_text("from amounts import area\n"
            "def volume(a: int,b: int,c: int) -> int: return area(a,b) - a")
    else:
        (src / "app.py").unlink()
        (src / "amounts.py").unlink()
        (src / "Box.kt").write_text("fun area(x: Int, y: Int): Int = x / y\n"
            "fun volume(a: Int,b: Int,c: Int): Int = area(y=b,x=a) - a")
        paths[0].write_text(json.dumps(dict(project="box", languages=["kotlin"], files=["Box.kt"])))
    paths[1].write_text('[["volume",[12,3,7],48],["volume",[6,2,9],18]]')
    paths[2].write_text(json.dumps([["volume", [18,3,4], expected]]))
    return paths


class SharedInputTest(unittest.TestCase):
    def test_only_the_independent_divisor_moves(self):
        from itertools import permutations
        from cascade_observer import shared_probe
        for i, j, spare in permutations(range(3)):
            args = [7] * 3
            args[i], args[j] = 12, 3
            q = shared_probe("cost", [["cost", args, 48]], (i, j, i))
            self.assertEqual((q["inputs"][i], q["inputs"][j], q["inputs"][spare]), (12, 4, 7))
            self.assertEqual((36, 60), (q["predicted_single"], q["predicted_pair"]))
            self.assertNotIn("unchanged", q)
            self.assertEqual(args[j], 3)
        for args, expected in (([0, 2, 9], 0), ([6, 2, 9], 17), ([4, 0, 1], 0),
                               ([2**30, 2, 0], 0), ([-6, 2, 0], 18), ([6, 2, False], 18)):
            self.assertIsNone(shared_probe("cost", [["cost", args, expected]], (0, 1, 0)))
        for roles in ((0, 1, 1), (0, 0, 0), (0, 1, 2), (-1, 1, -1)):
            self.assertIsNone(shared_probe("cost", [["cost", [12, 3, 12], 48]], roles))

    def test_dependent_inputs_do_not_borrow_the_other_lessons(self):
        import cascade_advice
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            project, examples, _ = shared_files(root, "python", 72)
            src = {p.name: p.read_bytes() for p in project.parent.glob("*.py")}
            public = json.loads(examples.read_text())
            functions, graph = repair_project.analyze("python", src, public)
            repair_project.focus("python", src, functions, graph, {0, 1})
            window = list(repair_project.candidates(functions, graph, {0, 1}, set()))
            first, second, _ = window
            effects = {(first[0], "*"): [24, 6], (second[0], "+"): [16, 9]}
            args = ("python", window, functions, src, public, [-8, -3], effects)
            with patch("cascade_library.Library", side_effect=AssertionError):
                self.assertEqual(cascade_advice.observe(root, *args)["reason"], "outside")
                self.assertIsNone(cascade_advice.anticipate(*args))
                self.assertEqual(cascade_advice.anticipate(*args, shared=True)["probe"]["inputs"], [12, 4, 7])
                effects[first[0], "*"][1] += 1
                self.assertIsNone(cascade_advice.anticipate(*args, shared=True))

    def test_all_ties_in_a_small_grid(self):
        from itertools import permutations
        from cascade_observer import change_probe, shared_probe
        count = 0
        for a in range(1, 37):
            for b in range(2, 9):
                value = a * b + a
                if a // b * a != value:
                    continue
                for i, j, spare in permutations(range(3)):
                    args = [7] * 3
                    args[i], args[j] = a, b
                    rows = [["cost", tuple(args), value]]
                    roles = (i, j, i)
                    self.assertIsNone(change_probe("cost", rows, roles))
                    q = shared_probe("cost", rows, roles)
                    sample = q["inputs"]
                    self.assertEqual((sample[i], sample[spare]), (a, 7))
                    d = sample[j]
                    self.assertEqual(abs(d - b), 1)
                    self.assertEqual(q["predicted_single"], a // d * a)
                    self.assertEqual(q["predicted_pair"], a * d + a)
                    self.assertNotEqual(q["predicted_single"], q["predicted_pair"])
                    count += 1
        self.assertEqual(count, 84)

    def test_question_and_control_in_both_languages(self):
        for language, answer, expected, status in (
            ("python", 60, 72, "verified"), ("kotlin", 36, 108, "verified"),
            ("python", 60, 108, "control_failed"), ("kotlin", 36, 72, "control_failed"),
        ):
            with self.subTest(language=language, status=status), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                (root / ".stand").mkdir()
                paths = shared_files(root, language, expected)
                src = paths[0].parent
                original = {p: p.read_bytes() for p in src.iterdir()}
                turns = []

                def post(route, message, text):
                    turns.append(text)
                    if len(turns) == 1:
                        self.assertIn("volume(12, 4, 7)", text)
                        for hidden in ("36", "60", "18, 3, 4"):
                            self.assertNotIn(hidden, text)
                        self.assertFalse(chat.reply(route, message, "без изменений"))
                        self.assertTrue(chat.reply(route, message, str(answer)))
                    else:
                        self.assertIn(f"volume(12, 4, 7) = {answer}", text)
                        self.assertTrue(chat.reply(route, message, "Подтверждаю"))

                def simulate_shared(boundary, lang, payload, parse):
                    files = payload["program"]
                    if lang == "kotlin":
                        inner, outer = files["Box.kt"].splitlines()
                    else:
                        inner, outer = files["amounts.py"], files["app.py"]
                    values = []
                    for _, (a, b, _) in payload["tests"]:
                        x = a // b if "/" in inner else a * b
                        values.append(x - a if " - " in outer else x + a if " + " in outer else x * a)
                    return values

                chat = Conversation(Address("desktop", "chat", "thread", "author"), lambda _: True, post, timeout=5)
                plan = repair_project.repair(*paths, conversation=chat)["plan"]
                with patch("mixed.checked_boundary"), patch("mixed.invoke", simulate_shared):
                    result = repair_project.repair(*paths, conversation=chat, confirm=plan, stand=root, out=root)
                self.assertEqual(status, result["status"], result)
                self.assertEqual(status == "verified", (root / "result.zip").exists())
                self.assertEqual((2, 4, 6), (len(turns), result["before_answer"], result["trials"]))
                if status == "verified":
                    self.assertEqual("pair" if answer == 60 else "single", result["corrections"][0]["selected"])
                self.assertEqual(original, {p: p.read_bytes() for p in src.iterdir()})
