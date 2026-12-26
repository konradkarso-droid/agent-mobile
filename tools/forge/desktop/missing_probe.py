"""P06. Один дополнительный тест при неполных результатах.

Принцип опыта Суда с обязательной отметкой. Подтверждённое отсутствие
расхождения относится только к выполненной пробе. Пропуск не даёт ответа.
"""
from collections import Counter
from itertools import product
import json

import level_choice
import probe_levels as lab


def next_probe(selector, form, required, observed, blocked):
    """Только показания данного сравнения. True означает обнаруженную разницу.
    Сбой чтения или отсутствие отчёта должны остаться за пределами observed."""
    keys = set(required)
    if (not required or len(keys) != len(required) or any(type(i) is not int or i not in range(10)
                                                         for i in (*required, *observed, *blocked))
            or not observed.keys() <= keys or not blocked <= keys or observed.keys() & blocked
            or any(type(value) is not bool for value in observed.values())):
        raise ValueError("Нужны разные позиции и однозначные результаты")
    if any(observed.values()):
        return "different", None
    if len(observed) == len(keys):
        return "all_checked", None
    candidates = tuple(i for i in required if i not in observed and i not in blocked)
    if not candidates:
        return "incomplete", None
    if len(candidates) == 1:
        return "probe", candidates[0]
    # Из прошлых наблюдений подходят те, где те же проверки
    # не выявили различия. При ничьей сохраняем порядок выбранного уровня.
    _, plan, _ = selector.choose(form, candidates)
    comparable = [row for row in selector.evidence(form) if not any(row[i] for i in observed)]
    first = max(plan, key=lambda i: sum(row[i] for row in comparable))
    return "probe", first


def measure(selector, control, width):
    stats = Counter()
    for (form, _), outcomes in control.items():
        for order in level_choice.rotate(tuple(range(width))):
            # Первый тест уже выполнен, один другой временно недоступен.
            # Ограничение перебирается независимо от его результата.
            for withheld in order[1:]:
                stats["runs"] += 1
                observed = {order[0]: outcomes[order[0]]}
                blocked = {withheld}
                state, test = next_probe(selector, form, order, observed, blocked)
                if state == "different":
                    stats["found_before"] += 1
                    continue
                remaining = tuple(i for i in order[1:] if i != withheld)
                _, base, _ = selector.choose(form, remaining)
                if state != "probe" or test not in remaining:
                    raise RuntimeError("Нарушена доступность проверки")
                # Только после фиксации всех вариантов открываем эталон.
                stats["one_more"] += 1
                stats["first_available"] += int(outcomes[remaining[0]])
                stats["level"] += int(outcomes[base[0]])
                stats["conditional"] += int(outcomes[test])
                stats["improved"] += int(outcomes[test] and not outcomes[base[0]])
                stats["regressed"] += int(not outcomes[test] and outcomes[base[0]])
                stats["possible"] += int(any(outcomes[i] for i in remaining))
                stats["only_blocked"] += int(outcomes[withheld] and not any(outcomes[i] for i in remaining))
                stats["silence_errors"] += int(any(outcomes[:width]))
                observed[test] = outcomes[test]
                status, _ = next_probe(selector, form, order, observed, blocked)
                if status == "all_checked" or (status == "different") != outcomes[test]:
                    raise RuntimeError("Пропуск стал ответом")
    return dict(stats)


def experiment():
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    known = [form for form in forms if form[-1] in level_choice.KNOWN]
    new = [form for form in forms if form[-1] not in level_choice.KNOWN]
    selector = level_choice.Selector(lab.evaluate(known, lab.TRAIN),
                                     lab.evaluate(known, level_choice.CALIBRATION))
    result = {}
    for series, scales in (("first", level_choice.FRESH), ("repeat", level_choice.REPEAT)):
        control = lab.evaluate(new, scales)
        result[series] = dict(small=measure(selector, control, 4), full=measure(selector, control, 10))
    return result


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
