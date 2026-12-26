"""P06. Единичное совпадение в завершившемся по лимиту заказе.
На следующем заказе можно изменить порядок, но нельзя зачесть чужую пробу."""
from collections import Counter
from dataclasses import dataclass
from itertools import product
import json

from expected_receipt import continuation
import level_choice
from missing_probe import next_probe
import probe_levels as lab


@dataclass(frozen=True)
class Hint:
    form: tuple
    matched: int

    def __post_init__(self):
        if type(self.matched) is not int or self.matched not in range(10):
            raise ValueError("Нет проверенной позиции")


def propose(selector, form, order, hint):
    """Только подсказка для нового заказа с той же расстановкой и теми же
    операциями. Доступность проверяется заново. Исходный вход сохраняется."""
    status, first = next_probe(selector, form, order, {}, set())
    if status != "probe":
        raise ValueError("Нет первой пробы")
    if hint is None or form != hint.form or len(order) < 2 or first != hint.matched:
        return first, first
    other, _ = continuation(selector, form, order, {}, first)
    return first, other


def experiment():
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    known = [f for f in forms if f[-1] in level_choice.KNOWN]
    fresh = [f for f in forms if f[-1] not in level_choice.KNOWN]
    selector = level_choice.Selector(lab.evaluate(known, lab.TRAIN), lab.evaluate(known, level_choice.CALIBRATION))
    earlier = lab.evaluate(fresh, level_choice.FRESH)
    report = {}
    for width in (4, 10):
        order = tuple(range(width))
        plans = {}
        for (form, scale), past in earlier.items():
            first, _ = propose(selector, form, order, None)
            if past[first]:
                continue
            # Первая задача остановлена. Из всей таблицы считан один ответ.
            # Вторая получает ровно одну свою пробу в каждом варианте.
            plans[form, scale] = propose(selector, form, order, Hint(form, first))
        for name, scales in (("repeat", level_choice.REPEAT), ("small", (1, 2, 5, 8))):
            later = lab.evaluate(fresh, scales)
            totals = Counter(orders=len(earlier), eligible=len(plans), helped=0, hurt=0)
            improved, lost = set(), set()
            for (form, scale), (first, advised) in plans.items():
                target = scales[level_choice.FRESH.index(scale)]
                results = later[form, target]
                # Простой сдвиг на соседнюю позицию проверяет, давал ли
                # пользу сам выбор, а не только смена первого примера.
                adjacent = order[(order.index(first) + 1) % width]
                totals.update(ordinary=int(results[first]), advised=int(results[advised]),
                              adjacent=int(results[adjacent]), possible=int(any(results[:width])))
                if results[first] != results[advised]:
                    totals["helped" if results[advised] else "hurt"] += 1
                    (improved if results[advised] else lost).add(form)
            totals.update(improved_forms=len(improved), lost_forms=len(lost))
            report[f"{name}_{width}"] = totals
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
