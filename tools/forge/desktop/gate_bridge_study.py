"""Воспроизведение переходов от текста до ответа на учебных заданиях.
Во временных каталогах исполняются только фрагменты фиксированного
генератора. Текст из журнала никогда не передаётся исполнителю.
"""
from collections import Counter, defaultdict
import json
from pathlib import Path
import tempfile

from gate_bridge import Bridge
from gate_bridge_review import LINKS, advance, request, review, spectra, stations
from gate_brief import Order
from gate_brief_study import CASES, PAIRS, build, expected, words
from gate_methods import inspect
from gate_methods_study import INPUTS, evidence
from gate_sources_study import challenge_lesson, switch
from project import describe
from research_gap import engine
from task_scale import Scale, dictionary
from task_transfer import Case


SCENARIOS = ("clean", "plan", "draft", "observation", "answer", "recovered",
             "cancelled_errors", "missing", "wrong_request")


def replay(path, lang, texts):
    """Моделируем обрыв между сохранением и приёмом на каждом шаге.
    Повторяем доставку и после потери подтверждения. Без повторного запуска."""
    chain = Bridge.create(path, stations(lang), texts[0])
    previous = chain.history().source
    for body in texts[1:]:
        packet = chain.prepare(previous, body)
        chain = Bridge(path, chain.order)
        history = chain.history()
        if history.pending != packet or history.received[-1] != previous:
            raise ValueError("Не восстановлен буфер")
        if chain.accept(history.pending) != "STORED" or chain.accept(packet) != "REPEAT":
            raise ValueError("Нарушена повторная доставка")
        previous = packet
    trail = chain.history()
    if not trail.complete or tuple(p.text for p in trail.received) != texts:
        raise ValueError("Потерян исходный текст или один из переходов")
    return chain, trail, review(trail, 100, lang)


def retry(chain, previous, decision, lang, by_code):
    """Только повтор стендовых данных. Ищем выполненный черновик
    по тексту генератора для исходной заявки, без эталона оценщика."""
    index = previous.stops.index(decision.first)
    task = previous.source.text
    draft = Order(100, task).draft(lang)
    recorded = by_code[draft]
    corrected = (task, task, draft, json.dumps(recorded[0]), json.dumps(recorded[0]))
    packet = chain.resume(previous, previous.received[index-1])
    for body in corrected[index:]:
        packet = chain.prepare(packet, body)
        if chain.accept(packet) != "STORED":
            raise ValueError("Повтор не принят")
    trail = chain.history()
    if (chain.history(1) != previous or trail.origin_generation != previous.origin_generation
            or trail.resumed_from != (1, index-1) or chain.accept(previous.received[-1]) != "REJECT"):
        raise ValueError("Смешение попыток")
    result = review(trail, 100, lang)
    if result.guard(recorded[0]) != "PASS":
        raise ValueError("Не удалось восстановить проверенную ветку")
    return index-1, len(corrected)-index


def lesson(send, lang, revision, forms, profiles, models, readings, decision):
    initial, control, repeat, raw, direct = readings
    case = Case(revision, initial)

    def guard(subject, result, graph):
        if result.status != "READY" or result.answer != subject.row:
            raise ValueError("Не подтверждён профиль")
        if decision is not None:
            checked = decision.guard(result.answer)
            if checked != "PASS":
                return checked
        # Журнал не голосует за поведение. Даже при совпадении с заданием
        # остаются контроль канала, проверки Кольца и Суд.
        checks = evidence("shipping", revision, lang, None, raw, direct)
        return inspect(INPUTS["shipping"], result.answer, profiles, *checks, policy="auto").status

    base, wide = models
    return challenge_lesson(send, lang, case, control, repeat, forms, base[case.row[:3]], wide,
                            "separate", guard=guard)


def early(path, lang, texts, index):
    # Стендовые тексты заранее известны только поставщику. Суду доступно
    # ровно то, что уже подтверждено. В частности, JSON ответа строится
    # только при вызове последнего поставщика.
    calls = []

    def build_next(stage, trail):
        calls.append(stage)
        item = texts[len(trail.received)]
        return json.dumps(item) if type(item) is tuple else item

    chain = Bridge.create(path, stations(lang), texts[0])
    result = advance(chain, 100, lang, build_next, lookup=lambda language, code: index.get(code))
    if result.first and result.first != chain.history().received[-1].route.receiver:
        raise ValueError("Шаг после остановки")
    return result, calls


def levels(lang, root, drafts, executions, index):
    """Каждый заказ против каждого черновика. Разметка и результаты
    запусков доступны только при подсчёте, после возврата проверяющего."""
    tally = Counter()
    for i, wanted in enumerate(PAIRS):
        for j, written in enumerate(PAIRS):
            task, plan = words(wanted, english=bool(i % 2)), words(wanted)
            code = drafts[written][lang]
            row = executions[written][0]
            decision, calls = early(root / f"scale-{lang}-{i}-{j}", lang, (task, plan, code, row, row), index)
            if wanted == written:
                if decision.status != "MATCH" or calls[-1] != "answer":
                    raise ValueError("Потерян верный черновик")
                tally["clean"] += 1
                continue
            if decision.status != "VETO" or calls != ["plan", "draft-"+lang]:
                raise ValueError("Не остановлен чужой черновик")
            proof = decision.witness
            position = (0 if proof.role == "free_delivery" else 3) + (101-proof.amount)
            if (proof.required != expected(wanted)[position] or proof.found != row[position]
                    or proof.required == proof.found):
                raise ValueError("Не подтверждён контрпример")
            tally[proof.scale] += 1
    return tally


def scenario(lang, drafts, executions, index, mode):
    """Материал одного опыта до подачи этапов проверяющему."""
    pair = PAIRS[index]
    other = (pair[0] ^ 1, pair[1])
    source = other if mode == "wrong_request" else pair
    plan = other if mode in ("plan", "recovered", "wrong_request") else pair
    version = other if mode in ("plan", "draft", "cancelled_errors", "wrong_request") else pair
    code = drafts[version][lang]
    actual = executions[version]
    if any(row != expected(version) for row in actual):
        raise ValueError("Программа не соответствует выбранной учебной версии")
    # При общей подмене расходятся показания и поведение программы.
    # При ошибке плана программа действительно собрана по другому правилу.
    corrupt = mode in ("observation", "answer", "cancelled_errors", "missing")
    received = tuple(switch(r, 1) for r in actual) if corrupt else actual
    observed = actual[0] if mode == "answer" else received[0]
    text = words(source, mask=2 if mode == "missing" else 3, english=bool(index % 2))
    return text, words(plan), code, observed, received, actual


def run(send, lang, root, drafts, executions, peer):
    profiles = tuple(row[0] for row in peer.values())
    forms = {p[:3] for p in profiles}
    models = ({s: Scale(dictionary(forms-{s}, forms), "profile") for s in forms},
              Scale(dictionary(None, forms), "profile"))
    by_code = {drafts[k][lang]: rows for k, rows in executions.items()}
    index_by_code = spectra(lang, by_code)
    totals = defaultdict(Counter)
    for index in range(len(PAIRS)):
        for mode in SCENARIOS:
            text, plan, code, observed, received, actual = scenario(
                lang, drafts, executions, index, mode)
            revision = describe("shipping", {"shop": lang}, {"shop": code.encode()})[1]
            steps = (text, plan, code, json.dumps(observed), json.dumps(received[0]))
            chain, trail, decision = replay(root / f"{lang}-{index}-{mode}.sqlite3", lang, steps)
            counts = totals[mode]
            counts.update(cases=1, **{decision.status: 1, "first_"+str(decision.first): 1,
                                     "final_"+str(decision.final): 1})
            for label, guard in (("prior", None), ("bridge", decision)):
                status, stored = lesson(send, lang, revision, forms, profiles, models, received, guard)
                counts[label+"_stored"] += int(stored)
                counts[label+"_false"] += int(stored and received[0][:3] != actual[0][:3])
                counts[label+"_defer"] += int(status == "DEFER")
                counts[label+"_veto"] += int(status == "VETO")
            if decision.status in ("VETO", "RECHECK"):
                retained, repeated = retry(chain, trail, decision, lang, by_code)
                counts.update(retried=1, retained=retained, repeated=repeated)
            # Сравниваем с остановкой до следующего этапа на новой цепочке.
            online, calls = early(root / f"early-{lang}-{index}-{mode}", lang,
                                  (text, plan, code, observed, received[0]), index_by_code)
            if online.first != ("request" if mode == "missing" else decision.first):
                raise ValueError("Расхождение при ранней проверке")
            counts["early_"+online.status] += 1
            counts["built_answers"] += int("answer" in calls)
            counts["built_observations"] += int("observation" in calls)
            counts["built_drafts"] += int("draft-"+lang in calls)
    return dict(paths=totals, scales=levels(lang, root, drafts, executions, index_by_code))


def linked():
    """Проверка сверху вниз. Независимая разметка по библиотеке четырёх
    операций. «До» оставляет две из них. Факты из черновика не участвуют."""
    totals = Counter()
    for lang, link in enumerate(LINKS):
        terms = [c[lang] for c in CASES] + [("до", "up to")[lang]]
        for a, first in enumerate(terms):
            for b, second in enumerate(terms):
                text = (f"Free delivery {first} 100. Bonus {second} 100" if lang else
                        f"Бесплатная доставка {first} 100. Бонус {second} 100")
                base = Order(100, text)
                task = request(text+". "+link, 100)
                options = [expected(pair) for pair in PAIRS
                           if all(i == j or (i == 4 and j >= 2) for i, j in zip((a, b), pair))]
                allowed = [r for r in options if all(not r[i+3] or r[i] for i in range(3))]
                status = task.state if task else "CONFLICT"
                target = ("CONFLICT" if not allowed else "DRAFT" if len(allowed) == 1 else "ASK")
                if status != target or (target == "DRAFT" and task.compare(allowed[0])[0] != "MATCH"):
                    raise ValueError("Неверно перенесено ограничение")
                totals[base.state+"_"+status] += 1
    return totals


def experiment():
    drafts = {pair: {lang: Order(100, words(pair)).draft(lang) for lang in ("python", "kotlin")}
              for pair in PAIRS}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        root = Path(work)
        rows = {lang: build(root, lang, drafts, probes=True) for lang in ("python", "kotlin")}
        results = {lang: run(send, lang, root, drafts, rows[lang], rows[peer])
                   for lang, peer in (("python", "kotlin"), ("kotlin", "python"))}
        return dict(**results, links=linked())


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
