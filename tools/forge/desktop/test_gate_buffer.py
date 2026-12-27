"""Проверки стенда D02 без устройств, сети и исполнительных полномочий."""
from dataclasses import replace
from itertools import product
import multiprocessing
import os
from pathlib import Path
import tempfile
import unittest

from gate_buffer import Buffer, Route
from gate_study import evidence, fill
from queue_mirror import Job
from queue_observation import Window
from source_check import Receipt, Scope, Trace
from task_scale import TASKS, Scale, dictionary
from task_scale_study import questions


def deliver(window, stop):
    """Учебная пара на пороге. Точка обрыва относится ко второй доставке."""
    for slot, value in (("delivery", 1), ("bonus", 0)):
        if slot == "bonus" and stop == "before":
            os._exit(21)
        run = window.enter("packet-" + slot, slot)
        if run is None:
            continue
        if slot == "bonus" and stop == "started":
            os._exit(22)
        window.finish(run, value)
        if slot == "bonus" and stop == "recorded":
            os._exit(23)


class BufferTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.models = {name: Scale(dictionary(), name) for name in TASKS}
        cls.route = Route("A", "phone", "pc", 1)
        cls.scopes = tuple(Scope("shipping", "v1", q) for q in questions(100))
        cls.data = evidence(cls.scopes, (True, False, False, True, True, False))

    def setUp(self):
        self.b = Buffer(self.route, self.scopes)

    def test_partial(self):
        # На границе одна функция истинна, другая ложна. Точного профиля ещё нет.
        for i in (4, 1):
            self.assertEqual(self.b.receive(self.route, self.data[i]), "STORED")
        same = self.models["same"]
        self.assertEqual(same.run(self.scopes, self.b.read).status, "MISSING")
        result, index = self.b.plan(same)
        self.assertEqual(result.status, "READY")
        self.assertIs(result.answer, False)
        self.assertIsNone(index)
        full, index = self.b.plan(self.models["profile"])
        self.assertEqual(full.status, "MISSING")
        self.assertNotIn(index, (4, 1, None))
        self.assertIsNone(full.answer)

    def test_every_partial_assignment(self):
        # Независимый эталон достраивает все сочетания на пустых местах.
        for row in product((False, True, None), repeat=6):
            missing = [i for i, v in enumerate(row) if v is None]
            mask = sum(1 << i for i in range(6) if i not in missing)
            data = evidence(self.scopes, row)
            b = fill(self.route, self.scopes, data, mask)
            completions = []
            for bits in product((False, True), repeat=len(missing)):
                complete = list(row)
                for i, bit in zip(missing, bits):
                    complete[i] = bit
                completions.append(tuple(complete))
            for name, model in self.models.items():
                values = {TASKS[name](c) for c in completions}
                for keep in (True, False):
                    result, index = b.plan(model, keep_order=keep)
                    if len(values) == 1:
                        self.assertEqual((result.status, result.answer, index),
                                         ("READY", next(iter(values)), None))
                    else:
                        self.assertEqual((result.status, result.answer), ("MISSING", None))
                        self.assertIn(index, missing)

    def test_preserving_order_only_shortens_the_path(self):
        # Все возможные значения, в том числе не встреченные в учебных версиях.
        for row in dictionary():
            data = evidence(self.scopes, row)
            for model in self.models.values():
                base = model.run(self.scopes, {r.trace.scope: r for r in data}.get)
                for mask in range(64):
                    b = fill(self.route, self.scopes, data, mask)
                    pending = [r for r in base.receipts if not b.read(r.trace.scope)]
                    for r in pending:
                        result, i = b.plan(model)
                        if result.status == "READY":
                            break
                        self.assertEqual(result.status, "MISSING")
                        self.assertEqual(r, data[i])
                        self.assertEqual(b.receive(self.route, r), "STORED")
                    final, _ = b.plan(model)
                    self.assertEqual((final.status, final.answer), ("READY", base.answer))

    def test_reorder_restart_and_repeat(self):
        # После обрыва владелец повторно подал сохранённые квитанции.
        # Сам буфер оперативный. Сравнение со сборкой без обрыва.
        full = fill(self.route, self.scopes, self.data, 63)
        for i in (5, 2, 0, 4, 3, 1):
            self.assertEqual(self.b.receive(self.route, self.data[i]), "STORED")
            self.assertEqual(self.b.receive(self.route, self.data[i]), "REPEAT")
        for model in self.models.values():
            self.assertEqual(self.b.plan(model), full.plan(model))

    def test_old_leader_task_and_other_addresses(self):
        for other in (replace(self.route, generation=2), replace(self.route, sender="other"),
                      replace(self.route, receiver="phone"), replace(self.route, order="B")):
            b = Buffer(other, self.scopes)
            self.assertEqual(b.receive(self.route, self.data[0]), "FOREIGN")
            self.assertIsNone(b.read(self.scopes[0]))
        for s in (replace(self.scopes[0], revision="v2"), replace(self.scopes[0], project="X"),
                  replace(self.scopes[0], question=questions(201)[0])):
            wrong = replace(self.data[0], trace=replace(self.data[0].trace, scope=s))
            self.assertEqual(self.b.receive(self.route, wrong), "OUT_OF_SCOPE")
        self.assertIsNone(self.b.read(self.scopes[0]))

    def test_conflict_blocks_a_previously_sufficient_answer(self):
        first, second = self.data[:2]
        for conflict in (replace(first, value=False),
                         replace(second, trace=replace(second.trace, packet=first.trace.packet))):
            b = fill(self.route, self.scopes, self.data, 1)
            self.assertEqual(b.plan(self.models["above"])[0].status, "READY")
            self.assertEqual(b.receive(self.route, conflict), "CONFLICT")
            self.assertEqual(b.plan(self.models["above"])[0].status, "CONFLICT")
            self.assertIsNone(b.read(self.scopes[0]))

    def test_cancelled_and_invalid(self):
        r = self.data[0]
        for bad in (None, replace(r, value=1), replace(r, trace=replace(r.trace, direct=False))):
            self.assertEqual(self.b.receive(self.route, bad), "INVALID")
        self.assertEqual(self.b.plan(self.models["above"])[0].status, "MISSING")
        self.b.receive(self.route, r)
        self.b.cancel()
        self.assertEqual(self.b.receive(self.route, r), "CANCELLED")
        self.assertEqual(self.b.plan(self.models["above"])[0].status, "CANCELLED")

    def test_no_guesses_from_a_narrow_dictionary(self):
        with self.assertRaises(ValueError):
            self.b.plan(Scale(dictionary([(True, False, False)]), "above"))

    def test_journal_recovery(self):
        # У проверяющего свой закрытый каталог. Повторный процесс знает
        # номер доставки, но не получает прежнее содержимое буфера.
        def attempt(window, stop, code):
            p = multiprocessing.get_context("spawn").Process(target=deliver, args=(window, stop))
            p.start()
            try:
                p.join(15)
                self.assertEqual(p.exitcode, code)
            finally:
                if p.is_alive():
                    p.kill()
                    p.join()
                p.close()

        for stop, code in (("before", 21), ("started", 22), ("recorded", 23)):
            with self.subTest(stop=stop), tempfile.TemporaryDirectory() as work:
                job = Job("shipping", self.route.order, "v1")
                window = Window.create(Path(work) / "journal.db", job)
                attempt(window, stop, code)
                prior = window.snapshot()
                self.assertTrue(prior.complete)
                attempt(window, None, 0)
                window.close()
                end = window.snapshot()
                self.assertTrue(end.complete and end.closed)
                self.assertEqual(len(end.receipts), 2)
                self.assertEqual(end.receipts[:len(prior.receipts)], prior.receipts)
                self.assertEqual(len(prior.receipts), 1 if stop == "before" else 2)

                b = Buffer(self.route, self.scopes)
                for entry in end.receipts:
                    self.assertEqual(entry.job, job)
                    if entry.result is None:
                        continue  # Запуск без ответа оставляет пробел.
                    self.assertIn(entry.result, (0, 1))
                    slot = {"delivery": 1, "bonus": 4}[entry.route]
                    trace = Trace(self.scopes[slot], "open", entry.execution)
                    self.assertEqual(b.receive(self.route, Receipt(trace, bool(entry.result))), "STORED")
                result, _ = b.plan(self.models["same"])
                if stop == "started":
                    self.assertEqual((result.status, result.answer), ("MISSING", None))
                else:
                    self.assertEqual((result.status, result.answer), ("READY", False))
                self.assertEqual(b.plan(self.models["profile"])[0].status, "MISSING")


if __name__ == "__main__":
    unittest.main()
