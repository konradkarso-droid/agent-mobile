"""Перенос словаря сравнений с расходов на доставку. Прогноз строится до
чтения целевой программы. Число запрошенных битов считаем на воспроизведении
одних и тех же запусков. Это не время работы и не размер файла на диске."""
from collections import Counter, defaultdict
from itertools import product
import json
from pathlib import Path
import tempfile

import code_gap_map as gap
from source_check import Receipt, Scope, Trace
from task_scale import FUNCTIONS, TASKS, Scale, dictionary


def questions(limit):
    return tuple((fn, (limit + delta, limit)) for fn in FUNCTIONS for delta in (1, 0, -1))


def train(folders, snapshot, lang):
    # Берём по одной копии на знак сравнения. Все ответы из исполнения.
    rows = tuple(("qualifies", args) for _, args in questions(10)[:3])
    if snapshot.sites != ("qualifies", "subtotal"):
        raise ValueError("Изменились роли функций")
    signatures = {gap.lab.run(folders, "expenses", key, lang, rows)
                  for key in snapshot.versions if key[1] == "-"}
    if len(signatures) != 4 or any(a == b for a, _, b in signatures):
        raise ValueError("Нет четырёх эталонов сравнения")
    return signatures


def measure(models, revision, observed, control, totals):
    scopes = tuple(Scope("shipping", revision, q) for q in questions(100))
    readings = {s: Receipt(Trace(s, "execution", str(i)), v)
                for i, (s, v) in enumerate(zip(scopes, observed, strict=True))}
    for task, model in models.items():
        for mode in ("fixed", "early", "auto"):
            result = model.run(scopes, readings.get, mode=mode)
            stats = totals[task][mode]
            stats.update(cases=1, reads=len(result.receipts), **{result.status: 1})
            if result.status == "READY":
                answer = model.decode(result.code) if mode == "auto" else result.answer
                if answer != result.answer:
                    raise ValueError("Код не воспроизводит ответ")
                stats.update(wrong=int(answer != TASKS[task](control)))
                stats["max_reads"] = max(len(result.receipts), stats["max_reads"])


def series():
    return defaultdict(lambda: defaultdict(Counter))


def stress(signatures, narrow, wide):
    # Искусственные дополнения. При совпадении двух первых ответов
    # остаются непросмотренные варианты на другой стороне порога.
    report = {"restricted": series(), "open": series()}
    extras = sorted(set(product((False, True), repeat=3)) - signatures)
    for i, (delivery, bonus) in enumerate(product(extras, sorted(signatures))):
        row = delivery + bonus
        for label, models in (("restricted", narrow), ("open", wide)):
            measure(models, f"synthetic-{i}", row, row, report[label])
    return {"extra": extras, "results": report}


def experiment():
    samples, _, _, _ = gap.prepare(include_reserve=False)
    report = {}
    with tempfile.TemporaryDirectory() as work:
        folders = gap.lab.build(Path(work), samples, {})
        for src, dst in (("python", "kotlin"), ("kotlin", "python")):
            signatures = train(folders, samples[src, "expenses"], src)
            target = samples[dst, "shipping"]
            gap.align(samples[src, "shipping"], target, questions(100))
            # Состав четырёх эталонов допустим только в закреплённых
            # копиях F33. Отдельно снимаем это условие для доставки.
            if (target.sites != ("Bonus.eligible", "Shipping.meets") or
                    set(target.versions) != set(product((">", ">=", "<", "<="), repeat=2))):
                raise ValueError("Другой состав версий")
            narrow = {task: Scale(dictionary(signatures, signatures), task) for task in TASKS}
            wide = {task: Scale(dictionary(None, signatures), task) for task in TASKS}
            results = {"restricted": series(), "open": series()}
            for key, files in target.versions.items():
                revision = gap.project.describe("shipping", {p: dst for p in sorted(files)}, files)[1]
                output = gap.lab.run(folders, "shipping", key, dst, questions(100) + questions(-37))
                for label, models in (("restricted", narrow), ("open", wide)):
                    measure(models, revision, output[:6], output[6:], results[label])
            report[dst] = {"training": src, "signatures": sorted(signatures), "real": results,
                           "synthetic": stress(signatures, narrow, wide)}
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
