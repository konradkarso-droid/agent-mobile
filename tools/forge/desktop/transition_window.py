"""P06. Границы между блоками расчёта остатка. Только стендовые данные.
Планировщик видит опубликованные требования и уже полученные ответы.
Готовит одну операцию за такт. Закрывает блок только отдельная квитанция.
"""
from collections import Counter
from dataclasses import dataclass
import json
from random import Random

from integer_ops import ADD, SUB


@dataclass(frozen=True)
class Spec:
    amounts: tuple
    # Остаток до первой операции и после каждой следующей. None означает
    # отсутствие требования, ноль является таким же требованием, как остальные.
    balances: tuple
    maximum: int = 31

    def __post_init__(self):
        if not (type(self.maximum) is int and 0 < self.maximum <= 255
                and 1 <= len(self.amounts) <= 256
                and len(self.balances) == len(self.amounts) + 1
                and all(type(x) is int and 0 < x <= self.maximum for x in self.amounts)
                and all(x is None or type(x) is int and 0 <= x <= self.maximum for x in self.balances)
                and self.balances[0] is not None and self.balances[-1] is not None):
            raise ValueError("Нужны суммы, допустимый диапазон и оба края расчёта")


@dataclass(frozen=True)
class View:
    forward: tuple
    backward: tuple
    both: tuple
    # Маски возможных остатков в местах передачи результата между блоками.
    balances: tuple


def choices(spec, receipts):
    """Бит k обозначает достижимый остаток k. На стыке проверяется
    совместимость одной операции с обоими краями, без перебора программ.
    Односторонние режимы служат для сравнения."""
    n = len(spec.amounts)
    if any(type(i) is not int or not 0 <= i < n or op not in (ADD, SUB)
           for i, op in receipts.items()):
        raise ValueError("Неверная квитанция")
    full = (1 << (spec.maximum + 1)) - 1
    masks = [full if x is None else 1 << x for x in spec.balances]
    left, right = masks.copy(), masks.copy()
    for i, d in enumerate(spec.amounts):
        op = receipts.get(i)
        plus = 0 if op == SUB else left[i] << d
        minus = 0 if op == ADD else left[i] >> d
        left[i + 1] &= plus | minus
    if not left[-1]:
        raise ValueError("Нет совместимого расчёта")
    for i in reversed(range(n)):
        op, d = receipts.get(i), spec.amounts[i]
        plus = 0 if op == SUB else right[i + 1] >> d
        minus = 0 if op == ADD else right[i + 1] << d
        right[i] &= plus | minus

    def allowed(before, after):
        for i, d in enumerate(spec.amounts):
            if i in receipts:
                yield {receipts[i]}
                continue
            ops = set()
            if (before[i] << d) & after[i + 1]:
                ops.add(ADD)
            if (before[i] >> d) & after[i + 1]:
                ops.add(SUB)
            yield ops

    return View(tuple(allowed(left, masks)), tuple(allowed(masks, right)),
                tuple(allowed(left, right)), tuple(a & b for a, b in zip(left, right)))


def prepare(options, pending, drafts, width=None, capacity=None):
    """Порядок поступления квитанций объявлен. Ближайшая из однозначных
    операций получает единственное место. При пересмотре снимаем устаревшие
    заготовки. Фиксированная ширина допускает только последние width тактов."""
    active = set(pending)
    kept = {i: op for i, op in drafts.items() if i in active and options[i] == {op}}
    if capacity is not None and len(kept) >= capacity:
        return kept
    for i in pending[:width]:
        if i not in kept and len(options[i]) == 1:
            kept[i] = next(iter(options[i]))
            break
    return kept


# Направление, горизонт в квитанциях, число мест для хранения заготовок.
POLICIES = {
    "forward": ("forward", None, None), "backward": ("backward", None, None),
    "fixed1": ("both", 1, None), "fixed4": ("both", 4, None), "fixed16": ("both", 16, None),
    "one": ("both", None, 1), "four": ("both", None, 4), "auto": ("both", None, None),
}


def trial(spec, order, receive, offset):
    """Два бюджета на одной ленте. На каждом такте или раз в четыре такта
    можно подготовить один блок. Все планы фиксируются до нового ответа."""
    n = len(spec.amounts)
    if sorted(order) != list(range(n)) or any(type(i) is not int for i in order):
        raise ValueError("Нужна перестановка всех блоков")
    if type(offset) is not int or offset not in range(4):
        raise ValueError("Неверное смещение")
    drafts = {(mode, name): {} for mode in ("all", "rare") for name in POLICIES}
    totals = Counter(blocks=n, programs=1, wait=0)
    receipts, started = {}, {}
    # Отдельно наблюдаем только незаданные границы разделов.
    inferred = set()
    edges = [i for i in range(8, n, 8) if spec.balances[i] is None]
    totals["edges"] = len(edges)
    for tick, index in enumerate(order):
        pending = order[tick:]
        view = choices(spec, receipts)
        for end in edges:
            if (end not in inferred and view.balances[end].bit_count() == 1
                    and any(len(ops) > 1 for ops in view.both[end-8:end])):
                inferred.add(end)
        for (mode, name), previous in drafts.items():
            if mode == "rare" and tick % 4 != offset:
                continue
            side, width, capacity = POLICIES[name]
            updated = prepare(getattr(view, side), pending, previous, width, capacity)
            drafts[mode, name] = updated
            if name == "auto":
                for pos in updated.keys() - previous.keys():
                    started[mode, pos] = tick
            key = f"{mode}_{name}_peak"
            totals[key] = max(totals[key], len(updated))

        op = receive(index)
        if op not in view.both[index]:
            raise ValueError("Новая квитанция противоречит требованиям")
        for (mode, name), plan in drafts.items():
            if index not in plan:
                continue
            if plan.pop(index) != op:
                raise RuntimeError("Неверная заготовка")
            totals[f"{mode}_{name}"] += 1
            if name == "auto":
                width = tick + 1 - started.pop((mode, index))
                bucket = "1" if width == 1 else "2_4" if width <= 4 else "5_16" if width <= 16 else "17_plus"
                totals[f"{mode}_width_{bucket}"] += 1
        receipts[index] = op
    totals["inferred"] = len(inferred)
    return totals


def example(rng, n):
    """Доверенная учебная цепочка. Никаких файлов проекта, исполнения
    сгенерированного кода или чтения закрытых примеров."""
    maximum = 31
    balances = [rng.randint(0, maximum)]
    amounts, signs = [], []
    for _ in range(n):
        d = rng.randint(1, 9)
        x = balances[-1]
        step = rng.choice([delta for delta in (d, -d) if 0 <= x + delta <= maximum])
        balances.append(x + step)
        amounts.append(d)
        signs.append(ADD if step > 0 else SUB)
    return tuple(amounts), balances, signs


def experiment(count=64):
    report = {}
    for n in (4, 16, 64, 128):
        rng = Random(7100 + n)
        for run in range(count):
            amounts, balances, signs = example(rng, n)
            order = list(range(n))
            rng.shuffle(order)
            for span in (None, 8):
                public = tuple(x if i in (0, n) or span and i % span == 0 else None
                               for i, x in enumerate(balances))
                for label, sequence in (("shuffle", order), ("ordered", list(range(n)))):
                    totals = trial(Spec(amounts, public), sequence, signs.__getitem__, run % 4)
                    key = f"{label}/{n}/" + ("sections" if span else "ends")
                    group = report.setdefault(key, Counter())
                    for name, value in totals.items():
                        if name.endswith("_peak"):
                            group[name] = max(group[name], value)
                        else:
                            group[name] += value
    return report


def holdout(count=128):
    """Новые цепочки с тем же распределением. При редких свободных тактах
    фиксированное окно 16 удерживает не более четырёх заготовок."""
    rng = Random(91983)
    report = {}
    for run in range(count):
        amounts, balances, signs = example(rng, 128)
        public = tuple(x if i % 8 == 0 else None for i, x in enumerate(balances))
        spec = Spec(amounts, public)
        order = list(range(128))
        rng.shuffle(order)
        for label, sequence in (("shuffle", order), ("ordered", list(range(128)))):
            totals = trial(spec, sequence, signs.__getitem__, run % 4)
            for name, fixed in (("one", "fixed4"), ("four", "fixed16")):
                group = report.setdefault(f"{label}/{name}", Counter())
                a, b = totals["rare_" + name], totals["rare_" + fixed]
                group["automatic"] += a
                group["fixed"] += b
                group["win" if a > b else "loss" if a < b else "tie"] += 1
    return report


if __name__ == "__main__":
    print(json.dumps({"study": experiment(), "holdout": holdout()}, indent=2))
