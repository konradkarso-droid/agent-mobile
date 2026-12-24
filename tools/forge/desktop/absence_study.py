"""Опыт F33 и P05. Можно ли снять ничью, узнав только о наличии изменения?

Две известные формулы из transfer_audit. Входы и ответы учебные. В ремонте
работает штатная очередь, исполнение копий имитирует compare_lessons.
"""

from collections import Counter
import json
from pathlib import Path
import tempfile
from unittest.mock import patch

import cascade_observer
import compare_lessons
import self_correction
import transfer_audit


def question(public):
    """Ищем соседа, где одна версия обязана сдвинуться, а другая стоит."""
    if not public:
        return None
    name = public[0][0]
    if cascade_observer.forecast(name, public, True).state != "both":
        return None
    for _, (a, b, c), anchor in public:
        for x in (a + 1, a - 1):
            args = [x, b, c]
            if any(row[1] == args for row in public):
                continue
            # Та же арифметика, границы Int и запрет отрицательного делимого.
            state = cascade_observer.forecast(name, [[name, args, anchor]], True).state
            if state in ("single", "pair"):
                return [name, args, anchor], state
    return None


def narrow(probe, unchanged):
    # Нет ответа — нет ни свидетельства, ни опровержения. Одного «изменилось»
    # хватает для сравнения версий, но точное число из него не восстанавливаем.
    if probe is None or type(unchanged) is not bool:
        return "both", None
    row, stable = probe
    if unchanged:
        return stable, row
    return ("pair" if stable == "single" else "single"), None


def grid():
    stats = Counter()
    # Все положительные целые c, дающие ничью в этой области.
    for a in range(1, 37):
        for b in range(2, 9):
            factor = a // b
            if factor <= 1 or a * b % (factor - 1):
                continue
            c = a * b // (factor - 1)
            goal = factor * c
            public = [["drawing", [a, b, c], goal]]
            old = self_correction.question(public, [factor - c], "drawing", (0, 1, 2))
            probe = question(public)
            stats["ties"] += 1
            if old:
                u, v = old["predicted_single"], old["predicted_pair"]
                stats["old_exact_split"] += u != v
                stats["old_change_split"] += (u == goal) != (v == goal)
            if probe is None:
                continue
            stats["new_change_split"] += 1
            # Назначение функции выбираем только после фиксации вопроса.
            x, y, z = probe[0][1]
            for truth, target in (("single", x // y * z), ("pair", x * y + z)):
                winner, derived = narrow(probe, target == goal)
                stats["wrong"] += winner != truth
                stats["exact_from_same"] += derived is not None
                stats["missing_kept_both"] += narrow(probe, None) == ("both", None)
                stats["silence_as_same_wrong"] += narrow(probe, True)[0] != truth
    return dict(stats)


def simulate(boundary, language, payload, parse):
    files = payload["program"]
    mapped = {"amounts.py": files["units.py"], "app.py": files["order.py"]}
    return compare_lessons.simulate(boundary, language, dict(payload, program=mapped), parse)


def first_gap(observation):
    """Ищем начало разрыва только у прогноза полного каскада.

    Если звено уже отсутствует, пустота ниже по цепи не даёт пяти
    независимых опровержений. Неполные прогоны не дают даже одного.
    """
    if observation["score"] != "false_alarm":
        return None
    return next(key for key, present in observation["links"].items() if not present)


def cascade():
    cases = dict(transfer_audit.targets("python"))
    shared = cases["scale"]["public"]
    probe = question(shared)
    # В двух заказах совпадают все открытые числа. Свидетельство независимого
    # источника задаёт опыт. В контроль не заглядываем даже при отказе.
    variants = [
        ("no_review", "scale", None, False),
        ("valid_pair", "area_plus", None, False),
        ("no_witness", "scale", None, True),
        ("same", "scale", True, True),
        ("changed", "area_plus", False, True),
        ("false_witness", "area_plus", True, True),
    ]
    result = {}
    with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", simulate):
        root = Path(work)
        seed = root / "seed"
        (seed / ".stand").mkdir(parents=True)
        for case in transfer_audit.sources("python"):
            trained, _ = transfer_audit.run(seed, "python", case, "teach")
            if trained.get("lesson_write") != "saved":
                raise ValueError("Нет проверенного урока")
        book, = (seed / ".stand").glob("forge-lessons-*.json")
        snapshot = book.read_bytes()

        def run(folder, case, memory, review=True):
            place = root / folder
            home = place / ".stand"
            home.mkdir(parents=True)
            path = home / book.name
            path.write_bytes(memory)
            report, _ = transfer_audit.run(place, "python", case, "consult", self_correct=review)
            return report, path.read_bytes()

        reference, _ = run("reference", cases["invoice"], snapshot)
        for tag, target, same, review in variants:
            winner, row = narrow(probe, same)
            case = dict(cases[target], public=shared + ([row] if row else []))
            forecast = transfer_audit.predict("python", case, review)
            first, memory = run(tag, case, snapshot, review)
            second, _ = run(tag + "_next", cases["invoice"], memory)
            observation = cascade_observer.observe(forecast, first, memory != snapshot, second, reference)
            result[tag] = dict(remaining=winner, status=first["status"], trials=first["trials"],
                               forecast=observation["score"], first_gap=first_gap(observation),
                               reverse_gap=observation["reverse_gap"],
                               changed_book=memory != snapshot, next_status=second["status"],
                               next_trials=second["trials"], next_lesson=second["lesson_decision"])
    return result


if __name__ == "__main__":
    print(json.dumps(dict(grid=grid(), cascade=cascade()), indent=2))
