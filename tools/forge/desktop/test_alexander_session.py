"""Договор от первой реплики до архива. Реальная изоляция в accept_mixed."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile

import alexander_session as agent


PROGRAM = ["Сделай калькулятор стоимости заказа", "цена количество доставка скидка",
           "12 3 5 2 = 39", "6 2 8 1 = 19", "7 4 0 3 = 25", "", "17 5 3 4 = 84", "90 0 0 0 = 0", ""]
REPAIR = ["Исправь функцию выбора строки", "Pick.kt", "pick.py", "pick", "2", "А|Б|А", "", "|Я|Я", " |Ю| ", ""]
YES = "Подтверждаю"


class SessionTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.state = self.root / ".stand"
        self.state.mkdir()
        for file in ("Pick.kt", "pick.py"):
            (self.root / file).write_bytes((agent.project.HERE / "orders" / file).read_bytes())
        self.allowed = True
        self.log = []
        mock = patch("stand.module")
        self.addCleanup(mock.stop)
        self.storage = mock.start()
        self.db = self.storage.return_value.Journal.return_value

    def turn(self, lines, coordinator=None):
        answers = iter(lines)
        def read(text):
            self.log.append(text)
            item = next(answers)
            return item() if callable(item) else item
        return agent.session(self.root, self.root, read, lambda: self.allowed, self.log.append, coordinator=coordinator)

    def test_refusal_or_question_is_not_consent(self):
        with patch("run_order.evaluate") as run:
            for no in ("нет", "да", "Подтверждаю?", "не надо", None):
                self.assertEqual(self.turn([*PROGRAM, no])["status"], "cancelled")
            self.assertEqual(self.turn(["Не делай калькулятор"])["status"], "cancelled")
            self.assertEqual(self.turn(["Он сказал «Исправь код»"])["status"], "cancelled")
            self.assertEqual(self.turn(["Привет", "Не знаю"])["status"], "cancelled")
            self.storage.assert_not_called()
            run.assert_not_called()
        self.assertFalse(list(self.state.iterdir()))

    def test_control_cannot_repeat_an_open_input(self):
        request = PROGRAM[:6] + ["12 3 5 2 = 39", "", YES]
        self.assertEqual(self.turn(request)["status"], "rejected")
        self.storage.assert_not_called()

    def test_program_receipt_and_private_control(self):
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25]]*2 + [[84,0]]*2):
            report = self.turn([*PROGRAM, YES])
        self.assertEqual(report["status"], "passed")
        self.assertIn("Я выполню это так", self.log[-2])
        self.assertIn("доставка", self.log[-2])
        self.assertEqual(self.db.finish.call_args.args[1], "passed")
        self.assertNotIn("17, 5, 3", str(self.db.finish.call_args))
        with zipfile.ZipFile(report["path"]) as archive:
            self.assertNotIn(b"17, 5, 3", b"".join(archive.read(k) for k in archive.namelist()))
        self.assertIn("контроль", agent.explain(report))

    def test_terminal_revoked_or_failed_control_prevents_publication(self):
        def revoke(*args):
            self.allowed = False
            return dict(status="passed"), b"never"
        with patch("run_order.evaluate", side_effect=revoke):
            self.assertEqual(self.turn([*PROGRAM, YES])["status"], "cancelled")
        self.allowed = True
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25]]*2 + [[84,0],[84,1]]):
            self.assertEqual(self.turn([*PROGRAM, YES])["status"], "mismatch")
        self.assertFalse(list(self.state.iterdir()))

    def test_changed_original_and_symlink_are_not_authorized(self):
        file = self.root / "Pick.kt"
        def change():
            file.write_text("changed")
            return YES
        with patch("run_order.evaluate") as run:
            self.assertEqual(self.turn([*REPAIR, change])["status"], "stale")
            file.unlink()
            file.symlink_to(self.root / "pick.py")
            self.assertEqual(self.turn([*REPAIR, YES])["status"], "rejected")
            run.assert_not_called()

    def test_no_execution_after_clarification_until_confirmed(self):
        with patch("run_order.evaluate", return_value=(
                dict(status="stopped", reason="needs_example", question=dict(inputs=["", "x"])), None)) as run:
            self.assertEqual(self.turn([*REPAIR, YES, "x", "отмена"])["status"], "cancelled")
            self.assertEqual(run.call_count, 1)
        self.assertFalse(list(self.state.iterdir()))

    def test_missing_isolation_is_visible(self):
        with patch("mixed.checked_boundary", return_value=None), patch("mixed.invoke") as run:
            result = self.turn(["Помоги", *PROGRAM, YES])
            self.assertEqual(result["status"], "blocked")
            self.assertIn("Песочница", agent.explain(result))
            run.assert_not_called()
            self.assertFalse(list(self.state.iterdir()))

    def test_owner_consent_precedes_gate_and_gate_can_refuse(self):
        controller = Mock(mode="program")
        with patch("run_order.evaluate") as run:
            self.assertEqual(self.turn([*PROGRAM[1:], "Отмена"], controller)["status"], "cancelled")
            controller.admit.assert_not_called()
            for refusal in (False, None, "allow", 1, OSError("обрыв")):
                controller.admit.side_effect = [refusal]
                self.assertEqual(self.turn([*PROGRAM[1:], YES], controller)["status"], "denied")
            run.assert_not_called()
        controller.verify.assert_not_called()

    def test_changed_task_and_terminal_after_gate(self):
        control = Mock(mode="repair")
        def revoke(*args):
            self.allowed = False
            return True
        def change(*args):
            (self.root / "Pick.kt").write_text("new")
            return True
        with patch("run_order.evaluate") as run:
            control.admit.side_effect = change
            self.assertEqual(self.turn([*REPAIR[1:], YES], control)["status"], "stale")
            control.mode = "program"
            control.admit.side_effect = revoke
            self.assertEqual(self.turn([*PROGRAM[1:], YES], control)["status"], "cancelled")
            run.assert_not_called()

    def test_loss_after_dispatch_never_falls_back_or_publishes(self):
        control = Mock(mode="program")
        control.admit.return_value = True
        control.verify.side_effect = EOFError("обрыв")
        with patch("run_order.evaluate", return_value=(dict(status="passed"), b"archive")) as run:
            result = self.turn([*PROGRAM[1:], YES], control)
            self.assertEqual(result["status"], "unknown")
            self.assertEqual(self.db.finish.call_args.args[1], "unknown")
            run.assert_called_once()
            self.assertFalse(list(self.state.iterdir()))

    def test_clarification_has_a_new_admission_and_no_hidden_input(self):
        control = Mock(mode="repair")
        control.admit.side_effect = [True, False]
        control.verify.return_value = True
        question = dict(status="stopped", reason="needs_example", question=dict(inputs=["", "x"]))
        with patch("run_order.evaluate", return_value=(question, None)) as run:
            self.assertEqual(self.turn([*REPAIR[1:], YES, "x", YES], control)["status"], "denied")
            run.assert_called_once()
        first, second = [call.args for call in control.admit.call_args_list]
        self.assertEqual(first[1], second[1])
        self.assertNotEqual(first[2], second[2])
        self.assertEqual(first[3:], (0, 1, 2))
        self.assertEqual(second[3:], (1, 2, 2))
        control.verify.assert_called_once_with("stopped", None, None)
        self.assertNotIn("Ю", str(control.mock_calls))

    def test_unknown_mode_is_not_a_standalone_dialogue(self):
        control = Mock(mode=None)
        self.assertEqual(self.turn([], control)["status"], "rejected")
        self.storage.assert_not_called()
        control.admit.assert_not_called()

    def test_controller_gets_counts_before_publication(self):
        control = Mock(mode="program")
        control.admit.return_value = True
        def verify(status, visible, hidden):
            self.assertEqual(status, "passed")
            self.assertEqual(visible, dict(total=3, kotlin=3, python=3))
            self.assertEqual(hidden, dict(total=2, kotlin=2, python=2))
            self.assertFalse(list(self.state.iterdir()))
            return True
        control.verify.side_effect = verify
        with patch("mixed.checked_boundary"), patch("mixed.invoke", side_effect=[[39,19,25]]*2 + [[84,0]]*2):
            result = self.turn([*PROGRAM[1:], YES], control)
        self.assertEqual(result["status"], "passed")
        self.assertTrue(Path(result["path"]).is_file())
        control.verify.assert_called_once()
