"""Восстановление текстовой задачи и локализация первого отклонения."""
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
import json
from pathlib import Path
import sqlite3
import tempfile
from unittest import TestCase

from gate_bridge import Bridge
from gate_bridge_review import advance, request, review, stations
from gate_brief import Order
from gate_brief_study import expected, words
from gate_sources_study import switch


class BridgeTest(TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.text = words((0, 1))
        self.row = expected((0, 1))
        self.path = self.root / "order.sqlite3"
        self.bridge = Bridge.create(self.path, stations("python"), self.text)
        self.start = self.bridge.history().source

    def send(self, body):
        packet = self.bridge.prepare(self.bridge.history().received[-1], body)
        self.assertEqual(self.bridge.accept(packet), "STORED")
        return packet

    def decision(self):
        return review(self.bridge.history(), 100, "python")

    def test_generic_text_exact_across_restart(self):
        original = "  Сравни два предложения.\r\n" + "Приложение 🗒\n"*200
        stops = ("просьба", "выдержки", "проверка")
        other = Bridge.create(self.root/"research", stops, original)
        packet = other.prepare(other.history().source, "  Один и тот же документ\n")
        opened = Bridge(other.path, other.order)
        self.assertEqual(opened.history().source.text, original)
        self.assertEqual(opened.history().pending, packet)
        self.assertEqual(opened.accept(packet), "STORED")
        self.assertEqual(review(opened.history(), 100, "kotlin").status, "UNSUPPORTED")
        self.assertEqual(opened.history().received[-1].text, packet.text)

    def test_packet_must_be_acknowledged_and_may_repeat(self):
        p = self.bridge.prepare(self.start, self.text)
        self.assertEqual(self.bridge.prepare(self.start, self.text), p)
        self.assertEqual(self.decision().status, "WAIT")
        with self.assertRaises(ValueError):
            self.bridge.prepare(self.start, "Другая версия")
        with self.assertRaises(ValueError):
            self.bridge.prepare(p, "Перескок")
        self.assertEqual(self.bridge.accept(replace(p, text=p.text+" ")), "REJECT")
        self.assertEqual(self.bridge.accept(replace(p, route=replace(p.route, receiver="answer"))), "REJECT")
        self.assertEqual(self.bridge.accept(p), "STORED")
        self.send(Order(100, self.text).draft("python"))
        self.assertEqual(self.bridge.accept(p), "REPEAT")

    def test_parallel_delivery_commits_once(self):
        packet = self.bridge.prepare(self.start, self.text)
        with ThreadPoolExecutor(4) as pool:
            outcomes = list(pool.map(self.bridge.accept, [packet]*4))
        self.assertCountEqual(outcomes, ["STORED", "REPEAT", "REPEAT", "REPEAT"])
        self.assertEqual(len(self.bridge.history().received), 2)

    def test_amendment_preserves_original_and_expires_delivery(self):
        old = self.bridge.prepare(self.start, self.text)
        new = self.bridge.revise(self.start, words((1, 0)))
        self.assertEqual(self.bridge.history().origin_generation, 2)
        self.assertEqual(self.bridge.history(1).source, self.start)
        self.assertEqual(self.bridge.history(1).pending, old)
        self.assertEqual(self.bridge.accept(old), "REJECT")
        with self.assertRaises(ValueError):
            self.bridge.revise(self.start, self.text)
        with self.assertRaises(ValueError):
            self.bridge.prepare(self.start, self.text)
        self.assertEqual(self.bridge.history().source, new)

    def test_no_mixing_identical_tasks(self):
        other = Bridge.create(self.root/"other", stations("python"), self.text)
        packet = self.bridge.prepare(self.start, self.text)
        other.prepare(other.history().source, self.text)
        self.assertEqual(other.accept(packet), "REJECT")
        with self.assertRaises(ValueError):
            Bridge(other.path, self.bridge.order).history()

    def test_missing_database_does_not_restart_the_task(self):
        self.path.unlink()
        with self.assertRaises(sqlite3.OperationalError):
            self.bridge.history()
        self.assertFalse(self.path.exists())

    def test_incomplete_journal_fails_closed(self):
        self.send(self.text)
        db = sqlite3.connect(self.path)
        self.addCleanup(db.close)
        with db:
            db.execute("DELETE FROM hop WHERE pos=1")
        with self.assertRaises(ValueError):
            self.bridge.history()

    def test_cannot_rewind_using_stale_view(self):
        old = self.bridge.history()
        self.send(self.text)
        with self.assertRaises(ValueError):
            self.bridge.resume(old, old.source)

    def test_recovery_keeps_prefix_and_first_error(self):
        plan = self.send(self.text)
        self.send(Order(100, words((1, 1))).draft("python"))
        self.send(json.dumps(self.row))
        old = self.send(json.dumps(self.row))
        decision = self.decision()
        self.assertEqual((decision.status, decision.first, decision.final), ("RECHECK", "draft-python", "MATCH"))
        self.assertEqual(decision.guard(self.row), "DEFER")
        snapshot = self.bridge.history()
        new = self.bridge.resume(snapshot, plan)
        self.assertEqual(self.bridge.history().resumed_from, (1, 1))
        self.assertEqual(self.bridge.history().origin_generation, 1)
        self.assertNotEqual(plan, new)
        self.assertEqual(self.bridge.accept(old), "REJECT")
        self.send(Order(100, self.text).draft("python"))
        self.send(json.dumps(self.row))
        self.send(json.dumps(self.row))
        self.assertEqual(self.bridge.history(1), snapshot)
        self.assertEqual(self.decision().guard(self.row), "PASS")
        self.assertEqual(self.decision().guard(switch(self.row, 1)), "DEFER")
        self.assertEqual(self.decision().guard(tuple(map(int, self.row))), "DEFER")

    def test_whole_request_is_not_a_summary(self):
        self.send(words((1, 1)))
        self.send(Order(100, words((1, 1))).draft("python"))
        self.send(json.dumps(switch(self.row, 1)))
        self.send(json.dumps(switch(self.row, 1)))
        d = self.decision()
        self.assertEqual((d.status, d.first, d.final), ("VETO", "plan", "VETO"))
        self.assertIn("от 100", d.reasons[0])
        self.assertEqual(d.guard(switch(self.row, 1)), "VETO")

    def test_unstated_equality_waits_for_owner(self):
        self.bridge.revise(self.start, "Бесплатная доставка от 100 ₽. Бонус до 100 ₽")
        plan = words((0, 2))
        self.send(plan)
        self.send(Order(100, plan).draft("python"))
        for _ in range(2):
            self.send(json.dumps(expected((0, 2))))
        self.assertEqual(self.decision().status, "ASK")
        self.assertEqual(self.decision().guard(expected((0, 2))), "DEFER")

    def test_unknown_text_conflict_and_foreign_draft(self):
        root = self.bridge.revise(self.start, "Сравни цены двух магазинов")
        self.assertEqual(self.decision().status, "UNSUPPORTED")
        root = self.bridge.revise(root, "Бонус от 100 ₽. Бонус более 100 ₽")
        self.assertEqual(self.decision().status, "CONFLICT")
        self.bridge.revise(root, self.text)
        self.send(self.text)
        self.send(Order(100, self.text).draft("python")+"# изменение")
        self.assertEqual(self.decision().status, "UNSUPPORTED")

    def test_wrong_type_and_missing_confirmation_cannot_pass(self):
        self.send(self.text)
        self.send(Order(100, self.text).draft("python"))
        self.send(json.dumps(self.row))
        packet = self.bridge.prepare(self.bridge.history().received[-1], json.dumps([1]*6))
        self.assertEqual(self.decision().status, "WAIT")
        self.bridge.accept(packet)
        self.assertEqual(self.decision().status, "UNSUPPORTED")

    def test_skip_next_supplier_before_draft(self):
        def build(stage, trail):
            self.assertEqual(stage, "plan")
            return words((1, 1))

        result = advance(self.bridge, 100, "python", build)
        self.assertEqual((result.status, result.first), ("VETO", "plan"))
        self.assertEqual((result.witness.amount, result.witness.required, result.witness.found),
                         (100, True, False))
        self.assertIsNone(self.bridge.history().pending)

    def test_bad_pending_draft_after_restart_never_reaches_observer(self):
        plan = self.send(self.text)
        self.bridge.prepare(plan, Order(100, words((1, 0))).draft("python"))
        reopened = Bridge(self.path, self.bridge.order)
        result = advance(reopened, 100, "python", lambda *_: self.fail("Лишний ход"))
        self.assertEqual((result.status, result.first, result.witness.scale),
                         ("VETO", "draft-python", "function"))
        self.assertIsNone(reopened.history().pending)

    def test_missing_or_different_spectrum_has_no_permissions(self):
        self.send(self.text)
        self.send(Order(100, self.text).draft("python"))
        for signs in (None, (">", ">")):
            check = advance(self.bridge, 100, "python", lambda *_: self.fail(),
                            lookup=lambda *_: signs)
            self.assertEqual((check.status, check.first), ("UNSUPPORTED", "draft-python"))
        with self.assertRaises(ValueError):
            advance(self.bridge, 100, "python", lambda *_: self.fail(), lookup=None)

    def test_matching_operator_in_modified_draft_is_inconclusive(self):
        self.send(self.text)
        self.send(Order(100, self.text).draft("python").replace("100", "120"))
        check = advance(self.bridge, 100, "python", lambda *_: self.fail())
        self.assertEqual(check.status, "UNSUPPORTED")

    def test_wrong_observation_cannot_call_answer(self):
        self.send(self.text)
        self.send(Order(100, self.text).draft("python"))
        self.send(json.dumps(expected((2, 1))))
        result = advance(self.bridge, 100, "python", lambda *_: self.fail("Ответ не нужен"))
        self.assertEqual((result.first, result.witness.scale), ("observation", "input"))
        self.assertIsNone(result.final)

    def test_derived_equality_needs_explicit_link(self):
        text = "Бесплатная доставка до 100. Бонус не более 100"
        rule = "Бонус только при бесплатной доставке"
        self.assertEqual(request(text, 100).state, "ASK")
        original = self.bridge.revise(self.start, text+". "+rule)
        result = advance(self.bridge, 100, "python", lambda *_: words((3, 2)))
        self.assertEqual(result.status, "VETO")
        self.assertIn(rule, result.reasons[0])
        self.assertTrue(result.witness.required)
        self.bridge.revise(original, text)
        self.assertEqual(advance(self.bridge, 100, "python", lambda *_: self.fail()).status, "ASK")

    def test_reverse_implication_is_not_assumed(self):
        rule = ". Bonus only with free delivery"
        for delivery, expected_sign in (("less than", "<"), ("at most", None)):
            order = request("Free delivery "+delivery+" 100. Bonus up to 100"+rule, 100)
            self.assertEqual(order.parts[1].sign, expected_sign)
        self.bridge.revise(self.start, "Free delivery less than 100. Bonus at most 100"+rule)
        self.assertEqual(advance(self.bridge, 100, "python", lambda *_: self.fail()).status, "CONFLICT")

    def test_early_clean_path_produces_answer_once(self):
        calls = []
        values = [self.text, Order(100, self.text).draft("python"), json.dumps(self.row), json.dumps(self.row)]

        def build(stage, trail):
            calls.append(stage)
            return values[len(trail.received)-1]

        for _ in range(2):
            check = advance(self.bridge, 100, "python", build)
            self.assertEqual(check.guard(self.row), "PASS")
        self.assertEqual(tuple(calls), stations("python")[1:])
