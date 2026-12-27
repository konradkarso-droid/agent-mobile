"""Границы вложенного опыта. Вычислитель и закрытый контроль проверяются
отдельно через gate_nested_study и gate_sources_study."""
from dataclasses import replace
from itertools import product
import unittest

from gate_buffer import Route
from gate_nested import Nested
from gate_nested_study import collect, proofs, sources
from gate_sources_study import narrow_order
from source_check import Receipt, Scope, Trace
from task_scale import Scale, dictionary
from task_scale_study import questions


class NestedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.scopes = tuple(Scope("shipping", "v1", q) for q in questions(100))
        cls.route = Route("task", "phone", "pc", 1)
        cls.same = Scale(dictionary(), "same")
        cls.profile = Scale(dictionary(), "profile")
        row = (True, True, False, True, False, False)
        cls.rows = proofs(cls.scopes, row, row, row)

    def setUp(self):
        self.graph = sources()
        self.graph.update({"derived": ("proxy",), "proxy": ("input-0",)})
        self.altered = list(self.rows)
        original = self.rows[4].control
        fake = replace(original, trace=Trace(original.trace.scope, "derived", "summary"))
        self.altered[4] = replace(self.rows[4], control=fake)

    def tree(self):
        return collect(self.route, self.scopes, self.altered, self.graph, 63)

    def silent(self, *args):
        self.fail("Неожиданный запрос")

    def options(self, scope):
        # Сначала та же сводка, только под другим номером.
        return (Trace(scope, "derived", "same-copy"), Trace(scope, "check-1", "extra"))

    def test_partial_closed_question_does_not_close_order(self):
        tree = collect(self.route, self.scopes, self.rows, self.graph, 18)
        self.assertIs(tree.plan(self.same)[0].answer, False)
        self.assertEqual(tree.plan(self.same, whole=True)[0].status, "MISSING")
        self.assertEqual(tree.plan(self.profile)[0].status, "MISSING")
        self.assertEqual(tree.recheck_one(self.silent, self.silent), "NOT_NEEDED")

    def test_one_local_failure(self):
        tree = collect(self.route, self.scopes, self.rows, self.graph, 47)
        bad = replace(self.rows[4], repeat=replace(self.rows[4].repeat, value=True))
        self.assertEqual(tree.receive(self.route, self.scopes[4], bad), "VETO")
        self.assertEqual(len(tree.children[0].export(whole=True)), 3)
        self.assertEqual(tree.plan(self.profile)[0].status, "VETO")
        self.assertEqual(tree.recheck_one(self.silent, self.silent), "VETO")

    def test_replay_and_conflict(self):
        tree = self.tree()
        self.assertEqual(tree.plan(self.profile)[0].status, "NO_CONTROL")
        calls = []
        def read(trace):
            calls.append(trace)
            return Receipt(trace, False)
        self.assertEqual(tree.recheck_one(self.options, read), "RECHECKED")
        self.assertEqual(calls, [self.options(self.rows[4].control.trace.scope)[1]])
        self.assertEqual(tree.receive(self.route, self.scopes[4], self.altered[4]), "REPEAT")
        self.assertEqual(tree.plan(self.profile)[0].status, "READY")
        first = self.rows[0]
        other = replace(first, original=replace(first.original, value=False))
        self.assertEqual(tree.receive(self.route, self.scopes[0], other), "CONFLICT")
        self.assertIsNone(tree.plan(self.profile)[0].answer)

    def test_no_retry_until_lucky(self):
        for status, read in (("NO_CONTROL", lambda t: None),
                             ("NO_CONTROL", lambda t: Receipt(replace(t, packet="other"), False)),
                             ("VETO", lambda t: Receipt(t, True))):
            tree = self.tree()
            self.assertEqual(tree.recheck_one(self.options, read), status)
            self.assertEqual(tree.recheck_one(self.silent, self.silent), status)
            self.assertIsNone(tree.plan(self.profile)[0].answer)

    def test_cross_branch_reused_packet(self):
        data = list(self.rows)
        t = replace(data[3].original.trace, packet=data[0].original.trace.packet)
        data[3] = replace(data[3], original=replace(data[3].original, trace=t))
        tree = collect(self.route, self.scopes, data, self.graph, 63)
        self.assertEqual(tree.plan(self.profile)[0].status, "NO_CONTROL")
        self.assertEqual(tree.recheck_one(self.options, self.silent), "NO_CONTROL")

    def test_unknown_origin_and_revision(self):
        tree = Nested(self.route, self.scopes, self.graph)
        s, row = self.scopes[0], self.rows[0]
        check = row.control
        for trace, expected in ((replace(check.trace, source="unknown"), "NO_CONTROL"),
                                (replace(check.trace, scope=s), "INVALID"),
                                (replace(check.trace, direct=False), "INVALID")):
            proof = replace(row, control=replace(check, trace=trace))
            self.assertEqual(tree.receive(self.route, s, proof), expected)
        self.assertEqual(tree.receive(self.route, replace(s, revision="v0"), row), "OUT_OF_SCOPE")
        self.assertEqual(tree.receive(replace(self.route, generation=2), s, row), "FOREIGN")
        self.assertEqual(tree.plan(self.profile)[0].status, "MISSING")

    def test_cancel_during_check(self):
        tree = self.tree()
        def read(trace):
            tree.cancel()
            return Receipt(trace, False)
        self.assertEqual(tree.recheck_one(self.options, read), "CANCELLED")
        self.assertEqual(tree.plan(self.profile)[0].status, "CANCELLED")
        self.assertEqual(tree.receive(self.route, self.scopes[4], self.altered[4]), "CANCELLED")

    def test_cancel_during_selection_does_not_read(self):
        tree = self.tree()

        def cancel(scope):
            tree.cancel()
            return self.options(scope)

        self.assertEqual(tree.recheck_one(cancel, self.silent), "CANCELLED")

    def test_two_dependencies_exceed_one_recheck(self):
        other = self.rows[5]
        trace = Trace(other.control.trace.scope, "derived", "second-copy")
        self.altered[5] = replace(other, control=replace(other.control, trace=trace))
        tree = self.tree()
        self.assertEqual(tree.recheck_one(self.options, self.silent), "NO_CONTROL")
        self.assertIsNone(tree.plan(self.profile)[0].answer)

    def test_one_delivery_and_one_bonus_can_reveal_a_difference(self):
        for a, b in product((False, True), repeat=2):
            row = (True, a, False, True, b, False)
            items = proofs(self.scopes, row, row, row)
            tree = collect(self.route, self.scopes, items, self.graph, 18)
            result = tree.plan(self.same)[0]
            self.assertEqual(result.status, "MISSING" if a == b else "READY")
            self.assertEqual(result.answer, None if a == b else False)

    def test_requirements_cannot_be_filled_from_a_guess(self):
        pairs = ((True, False), (False, False))
        self.assertEqual(narrow_order(pairs, (1,), lambda _: False)[0], pairs)
        # Решающее условие оставляет один вариант. Второе, обязательное,
        # опровергает его. Принять первый вариант сразу было бы ошибкой.
        result, path = narrow_order(pairs, (1, 0), lambda _: True)
        self.assertEqual(path, ((0, 1), (1, 0)))
        self.assertFalse(result)
        with self.assertRaises(ValueError):
            narrow_order(pairs, (0,), lambda _: None)
