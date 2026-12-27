"""D02. Связанные правила и цена проверки на одном и том же потоке.
Считаем уточнения и контрольные чтения. Токены и время не моделируются."""
from collections import Counter
from dataclasses import dataclass
from itertools import product
import json
from pathlib import Path
from random import Random
import tempfile

from gate_brief_study import build
from gate_buffer import Route
from gate_cascade import (CHAIN, TOGETHER, INDEX, WORLDS, Fact, candidates,
                          choose, decide, propagate, reconcile)
from gate_nested_study import collect, examine, proofs, sources
from research_gap import engine
from source_check import Scope, Trace, select
from task_scale import Scale, dictionary
from task_scale_study import questions

SETS = dict(separate=(), one=CHAIN[:1], chain=CHAIN, together=TOGETHER)


def fact(i, value):
    return Fact(f"example-{i}", i, value)


def complete(links, given, truth, policy):
    """Только имитатор владельца открывает ответ и только после выбора вопроса."""
    facts = tuple(given)
    asked = []
    while True:
        if policy == "central":
            left = candidates(links, facts)
            question = choose(left)
            result = left[0] if len(left) == 1 else None
        else:
            view = decide(() if policy == "separate" else links, facts)
            if view.status not in ("DRAFT", "ASK"):
                raise ValueError("Разногласие на совместимом наборе")
            result = view.values
            question = (next((i for i in INDEX if result[i] is None), None)
                        if policy == "ordered" else view.question)
        if question is None:
            if result != truth or result not in candidates(links, given):
                raise ValueError("Неверное завершение")
            return tuple(asked)
        if question in {f.role for f in facts} or len(asked) >= 3:
            raise ValueError("Повтор вопроса")
        asked.append(question)
        facts += (fact(question, truth[question]),)


def measure(links):
    stats = Counter()
    for truth in candidates(links, ()):
        for mask in range(8):
            given = tuple(fact(i, truth[i]) for i in INDEX if mask & (1 << i))
            paths = {p: complete(links, given, truth, p)
                     for p in ("separate", "ordered", "central", "combined")}
            if paths["central"] != paths["combined"]:
                raise ValueError("Пути центрального и совместного расчёта разошлись")
            for policy, path in paths.items():
                stats[policy] += len(path)
                stats[policy + "_within_one"] += int(len(path) <= 1)
            # Участники получают разные подмножества. Оба знают связи.
            shards = (given[::2], given[1::2])
            solo = [len(candidates(links, group)) == 1 for group in shards]
            stats.update(cases=1, no_question=int(not paths["combined"]),
                         either_alone=int(any(solo)),
                         only_after_exchange=int(not any(solo) and not paths["combined"]),
                         longer=int(len(paths["combined"]) > len(paths["ordered"])))
            for budget in (1, 2):
                supplied = given
                for left in range(budget, -1, -1):
                    view = decide(links, supplied, remaining=left)
                    if view.status != "ASK":
                        break
                    i = view.question
                    supplied += (fact(i, truth[i]),)
                if view.status not in ("DRAFT", "DEFERRED") or view.status == "DRAFT" and view.values != truth:
                    raise ValueError("Неверное решение при ограниченном бюджете")
                stats[f"adaptive_{budget}"] += int(view.status == "DRAFT")
                stats[f"balanced_{budget}"] += int(len(paths["combined"]) <= budget)
    return stats


def reversed_link():
    """Первая доска прочитала «только при» в обратную сторону. Во второй
    серии ту же ошибку внесли в общий вход до разделения досок."""
    stats = Counter()
    for pos, (a, b) in enumerate(CHAIN):
        broken = CHAIN[:pos] + ((b, a),) + CHAIN[pos + 1:]
        for truth in candidates(CHAIN, ()):
            for mask in range(8):
                given = tuple(fact(i, truth[i]) for i in INDEX if mask & (1 << i))
                local = propagate(broken, given)
                other = candidates(CHAIN, given)
                checked = reconcile(local, other, CHAIN, given)
                both = decide(broken, given)
                incorrect = any(v is not None and v != truth[i] for i, v in enumerate(both.values))
                if checked.status == "DRAFT" and checked.values != truth:
                    raise ValueError("Проверка пропустила неверный черновик")
                stats.update(cases=1, stopped=int(checked.status == "DISAGREE"),
                             hidden_wrong_fields_cases=int(incorrect),
                             hidden_wrong_drafts=int(both.status == "DRAFT" and incorrect),
                             caught_wrong_drafts=int(both.status == "DRAFT" and incorrect
                                                     and checked.status == "DISAGREE"))
    return stats


def audit_rows(send, rows):
    """Суд по первым двум функциям сохраняет старый протокол P06.
    Купон проверяется отдельно на всех входах, не меняя ему имя ради Суда."""
    stats = Counter()
    model = Scale(dictionary(), "profile")
    for number, (truth, readings) in enumerate(rows.items()):
        expected = tuple(bit for eq in truth for bit in (True, eq, False))
        if readings != (expected,) * 3:
            raise ValueError("Код не выполняет требование")
        scopes = tuple(Scope("shipping", f"cascade-{number}", q) for q in questions(100))
        tree = collect(Route(f"check-{number}", "build", "review", 1), scopes,
                       proofs(scopes, *(row[:6] for row in readings)), sources(), 63)
        result, _ = tree.plan(model)
        if result.answer != expected[:6] or examine(send, model, tree, result) != ("FIT", 6):
            raise ValueError("Суд не подтвердил поведение двух функций")
        stats.update(programs=1, calls=27, court_checks=6, coupon_checks=9)
    return stats


@dataclass(frozen=True)
class Pending:
    number: int
    since: int
    origin: Fact
    impact: int


def schedule(arrivals, policy, horizon):
    """Планировщику известны время поступления и последствия, но не верность.
    Один такт даёт одну независимую проверку. Порядок при ничьей — входной."""
    queue, chosen = [], []
    for now in range(horizon):
        queue.extend(item for item in arrivals if item.since == now)
        if not queue:
            continue

        def key(item):
            delay = now - item.since
            if policy == "fifo":
                return 0
            if policy == "impact":
                return item.impact
            if policy == "age":
                return item.impact + delay
            raise ValueError("Неизвестный порядок")
        candidate = max(queue, key=key)
        chosen.append((now, candidate))
        queue.remove(candidate)
    return chosen, queue


def backlog(rounds=120):
    """В каждом потоке по две заявки за такт, потом четыре такта на разбор.
    Скрытые ответы хранятся вне очереди. Исправность и ошибка представлены
    поровну для каждой комбинации правила и верного профиля."""
    rows = tuple(product(candidates(CHAIN, ()), INDEX, (False, True)))
    stats = {p: Counter() for p in ("fifo", "impact", "age")}
    for seed in range(rounds):
        arrivals, controls = [], {}
        for n, (truth, role, damage) in enumerate(Random(seed).sample(rows, len(rows))):
            original = Fact(f"record-{n}", role, truth[role] ^ damage)
            impact = sum(v is not None for v in decide(CHAIN, [original]).values)
            arrivals.append(Pending(n, n // 2, original, impact))
            controls[n] = truth
        for policy, totals in stats.items():
            selected, left = schedule(arrivals, policy, 16)
            if len(selected) != 16 or len(left) != 8:
                raise ValueError("Разный бюджет")
            times = [now - t.since for now, t in selected] + [16 - t.since for t in left]
            totals["max_wait"] = max(totals["max_wait"], max(times))
            totals.update(rounds=1, checks=len(selected), waiting=len(left),
                          pending_fields=sum(t.impact for t in left),
                          unreviewed_from_first_half=sum(t.since < 6 for t in left))
            for _, item in selected:
                f = item.origin
                truth = controls[item.number]
                # Независимое условие сверяется с первичным фактом. При
                # расхождении отзывается вся ветвь, без подмены ответа.
                if truth[f.role] == f.answer:
                    totals.update(confirmed=item.impact)
                else:
                    values = decide(CHAIN, [f]).values
                    wrong = sum(v is not None and v != truth[i] for i, v in enumerate(values))
                    totals.update(disputed=1, wrong_identified=wrong)
    return stats


def shared_error(links):
    """Прямое показание и его сводка не образуют независимую пару."""
    stats = Counter()
    for truth, i in product(candidates(links, ()), INDEX):
        wrong = fact(i, not truth[i])
        view = decide(links, [wrong])
        scope = Scope("shop", "v1", (i, 100))
        first = Trace(scope, wrong.source, "first")
        copy = Trace(scope, "summary", "copy")
        control = Trace(scope, "order", "check")
        graph = {wrong.source: (), "summary": (wrong.source,), "order": ()}
        if select(scope, [first], [copy], graph, replay=True) is not None:
            raise ValueError("Копия принята за контроль")
        if select(scope, [first], [copy, control], graph, replay=True) != control:
            raise ValueError("Не найден независимый пример")
        independent = Fact(control.source, i, truth[i])
        if decide(links, [wrong, independent]).status != "CONFLICT":
            raise ValueError("Пропущен конфликт")
        if any(v is not None for v in decide(links, ()).values):
            raise ValueError("Остался вывод после отзыва")
        stats.update(errors=1, blocked_copies=1, conflicts=1,
                     wrong_fields=sum(v is not None and v != truth[j] for j, v in enumerate(view.values)))
    return stats


def experiment():
    report = {name: dict(orders=measure(links), damage=shared_error(links)) for name, links in SETS.items()}
    drafts = {}
    for links in SETS.values():
        for truth in candidates(links, ()):
            for mask in range(8):
                given = [fact(i, truth[i]) for i in INDEX if mask & (1 << i)]
                path = complete(links, given, truth, "combined")
                result = decide(links, given + [fact(i, truth[i]) for i in path])
                code = {lang: result.draft(lang) for lang in ("python", "kotlin")}
                if code != drafts.setdefault(truth, code):
                    raise ValueError("Способ вывода изменил код")
    if set(drafts) != set(WORLDS):
        raise ValueError("Не все программы построены")
    with tempfile.TemporaryDirectory() as work, engine() as send:
        runs = {lang: audit_rows(send, build(Path(work), lang, drafts, coupon=True))
                for lang in ("python", "kotlin")}
    return dict(links=report, reversed_link=reversed_link(), queue=backlog(), runs=runs)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
