"""Опыт D02 на учебном магазине. Основная серия воспроизводит пять
остановок до ответа из опыта с цепочкой Врат. Вызовы настоящих программ
сделаны заранее. Сценарий видит поставщик, прогнозу виден только этап.
"""
import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
import json
from pathlib import Path
from statistics import median
import tempfile
from time import perf_counter_ns, process_time_ns

from gate_bridge import Bridge
from gate_bridge_review import advance, review, spectra, stations
from gate_bridge_study import lesson, scenario
from gate_brief import Order
from gate_brief_study import PAIRS, build, expected, words
from gate_extra import forecast, probe
from project import describe
from task_scale import Scale, dictionary

MAIN = ("plan", "recovered", "draft", "cancelled_errors", "observation")
PRICES = (1, 2, 3, 4)
LANGUAGES = ("python", "kotlin")


@dataclass(frozen=True)
class Result:
    stage: str
    status: str
    reused: bool
    prefix: tuple


def timed(samples, name, fn):
    if samples is None:
        return fn()
    start, cpu = perf_counter_ns(), process_time_ns()
    result = fn()
    samples[name].append((process_time_ns()-cpu, perf_counter_ns()-start))
    return result


def blocked_lesson(lang, readings):
    """Пробуем пополнить временное Кольцо. Даже при настоящем исправлении
    проба не должна дойти до вызова обучающего судьи."""
    profiles = tuple(rows[0] for rows in readings.values())
    forms = {row[:3] for row in profiles}
    models = ({r: Scale(dictionary(forms-{r}, forms), "profile") for r in forms},
              Scale(dictionary(None, forms), "profile"))

    def unexpected(*args):
        raise ValueError("Пробная ветка дошла до записи")

    def check(code, rows, trial):
        revision = describe("shipping", {"shop": lang}, {"shop": code.encode()})[1]
        if lesson(unexpected, lang, revision, forms, profiles, models, rows, trial) != ("DEFER", False):
            raise ValueError("Кольцо приняло пробную ветку")
    return check


def resume(bridge, trail, lang, table, lookup, candidate):
    """На стенде пересобираем прерванную ветку до нового наблюдения.
    При успехе сохраняем только код. План строится заново по заданию.
    В обоих режимах проверяем заново весь путь, до ответа не доходим."""
    source = trail.source.text
    previous = bridge.resume(trail, trail.received[-2])
    for stage in trail.stops[len(trail.received)-1:-1]:
        if stage == "plan":
            text = source
        elif stage == "draft-" + lang:
            text = candidate if candidate is not None else Order(100, source).draft(lang)
        else:
            text = json.dumps(table[previous.text][0])
        packet = bridge.prepare(previous, text)
        if bridge.accept(packet) != "STORED":
            raise ValueError("Не подтверждён переход")
        previous = packet
        check = review(bridge.history(), 100, lang, lookup=lookup)
        if check.status != "WAIT" or check.guard(()) == "PASS":
            raise ValueError("Нарушена повторная проверка")
    current = bridge.history()
    if (current.complete or current.pending or current.received[-1].route.receiver != "observation"
            or bridge.history(trail.source.route.generation) != trail):
        raise ValueError("Потеря истории или лишний переход")


def case(path, lang, drafts, table, readings, lookup, check_ring, index, mode, *,
         policy, peer=None, samples=None):
    task, plan, code, observed, received, _ = scenario(
        lang, drafts, readings, index, "recovered" if mode == "shift" else mode)
    if mode == "shift":
        a, b = PAIRS[index]
        code = drafts[a, b ^ 1][lang]
        observed = table[code][0]
    steps = (task, plan, code, observed, received[0])
    bridge = Bridge.create(path, stations(lang), task)

    def supplier(stage, trail):
        if stage != trail.stops[len(trail.received)]:
            raise ValueError("Запрошен чужой шаг")
        part = steps[len(trail.received)]
        return json.dumps(part) if isinstance(part, tuple) else part

    stop = advance(bridge, 100, lang, supplier, lookup=lookup)
    trail = bridge.history()
    stage = stop.first
    if stop.status != "VETO" or trail.complete or stage != trail.received[-1].route.receiver:
        raise ValueError("Ожидалось первое расхождение")
    # Цена 3 объявлена для проверки решения на реальной цепочке.
    # Остальные отношения цен сравниваются при повторе журнала.
    if policy == "forecast":
        take, _ = timed(samples, "forecast", lambda: forecast(
            stage, history_for(peer, index, MAIN) if stage == "plan" else (), 3))
    elif policy in ("all", "return"):
        take = policy == "all"
    else:
        raise ValueError("Неизвестный режим")
    status, candidate = "RETURN", None
    if take:
        supplied = []

        def shadow(name, old):
            supplied.append(supplier(name, old))
            return supplied[-1]

        trial = timed(samples, policy+".probe."+stage.split("-")[0],
                      lambda: probe(bridge, trail, 100, lang, shadow, lookup=lookup))
        if (len(supplied) != 1 or not trial.called or trial.guard(()) != "DEFER"
                or bridge.history() != trail or review(trail, 100, lang, lookup=lookup) != stop):
            raise ValueError("Проба изменила исходную ветку или получила право на запись")
        status = trial.status
        check_ring(code, table[code] if mode == "shift" else received, trial)
        if status == "CANDIDATE":
            # После решения открываем независимую разметку и все исполнения
            # по точному тексту. Повторный запуск в этот момент не имитируем.
            rows = table[supplied[0]]
            if any(row != expected(PAIRS[index]) for row in rows):
                raise ValueError("Ложная самокоррекция")
            candidate = supplied[0]
    timed(samples, "resume."+policy, lambda: resume(bridge, trail, lang, table, lookup, candidate))
    return Result(stage, status, candidate is not None, tuple(p.text for p in trail.received))


def history_for(rows, index, modes):
    # Другой язык, без обеих версий той же пары правил.
    return tuple((result.stage, result.reused) for (i, mode), result in rows.items()
                 if mode in modes and i != index)


def compare(rows, peer, modes, training):
    """Стоимость различающейся части. Общие операции исключены. Исполнение
    прогнозиста не входит в условную цену и измеряется отдельным запуском."""
    output = {}
    for price in PRICES:
        totals = defaultdict(Counter)
        for (index, mode), result in rows.items():
            if mode not in modes:
                continue
            plan = result.stage == "plan"
            choice, _ = forecast(result.stage, history_for(peer, index, training), price)
            for policy, take in (("return", False), ("all", True), ("plan", plan), ("forecast", choice)):
                saved = take and result.reused
                fresh = result.stage != "observation" and not saved
                totals[policy].update(cases=1, extra=int(take), reused=int(saved), fresh=int(fresh),
                                      cost=int(take)+price*int(fresh))
        output[str(price)] = totals
    return output


def experiment(samples=None):
    drafts = {pair: {lang: Order(100, words(pair)).draft(lang) for lang in LANGUAGES}
              for pair in PAIRS}
    more = MAIN + ("shift",)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        rows, inputs = {}, {}
        for lang in LANGUAGES:
            readings = build(root, lang, drafts, probes=True)
            table = {drafts[k][lang]: v for k, v in readings.items()}
            signs = spectra(lang, table)
            if set(signs) != set(table):
                raise ValueError("Неполный разбор спектрометра")
            inputs[lang] = (lang, drafts, table, readings, lambda l, code, s=signs: s.get(code),
                            blocked_lesson(lang, readings))
            rows[lang] = {}
            for i in range(len(PAIRS)):
                for mode in more:
                    rows[lang][i, mode] = case(root/f"{lang}-{i}-{mode}", *inputs[lang], i,
                                               mode, policy="all", samples=samples if mode in MAIN else None)
        results = {}
        for lang, other in (LANGUAGES, LANGUAGES[::-1]):
            actual, peer = rows[lang], rows[other]
            counts = defaultdict(Counter)
            blocked = 0
            for (i, mode), result in actual.items():
                counts[mode][result.status] += 1
                blocked += int(result.status != "RETURN")
                if mode == "shift":
                    continue
                for policy in ("return", "forecast"):
                    replay = case(root/f"{lang}-{i}-{mode}-{policy}", *inputs[lang], i, mode,
                                  policy=policy, peer=peer, samples=samples)
                    blocked += int(replay.status != "RETURN")
                    if (replay.prefix != result.prefix or replay.status != (
                            result.status if policy == "forecast" and result.stage == "plan" else "RETURN")):
                        raise ValueError("Не совпали выбор или начало цепочки")
            ties = 0
            for i in range(len(PAIRS)):
                group = [actual[i, mode] for mode in ("plan", "recovered", "shift")]
                if len({r.prefix for r in group}) != 1 or sum(r.reused for r in group) != 1:
                    raise ValueError("Не получились неразличимые начала")
                ties += 1
            results[lang] = dict(outcomes=counts, identical_groups=ties, blocked_lessons=blocked,
                                 main=compare(actual, peer, MAIN, MAIN),
                                 old_history=compare(actual, peer, more, MAIN),
                                 new_history=compare(actual, peer, more, more))
        return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--timing", action="store_true", help="Отдельный замер процессора и ожидания")
    args = parser.parse_args()
    times = defaultdict(list) if args.timing else None
    data = experiment(times)
    if times is not None:
        data["timing"] = {}
        for label, rows in times.items():
            cpu, wall = zip(*rows)
            data["timing"][label] = dict(count=len(rows), median_cpu_ns=median(cpu),
                                         median_wall_ns=median(wall), total_cpu_ns=sum(cpu),
                                         total_wall_ns=sum(wall))
    print(json.dumps(data, indent=2))
