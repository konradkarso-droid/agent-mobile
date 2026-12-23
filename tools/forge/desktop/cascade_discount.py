"""P05. Верная выдача с опровержением полезной подсказки на открытых примерах."""

import argparse
import json
from pathlib import Path
import tempfile

import cascade_library as memory
import cascade_observer
import cascade_recovery
import lesson_audit
import project_lessons
import transfer_audit as bench


def order(language, name, rows, *, single=False):
    # Прямой вызов без переменной. Третий операнд отрицателен.
    data = [(a, b, -d, -(a // b)*d if single else a*b-d) for a,b,d in rows]
    return bench.calculation(language, name, data, local=False)


def classify(language, case):
    name = case["name"]
    if case["files"] != bench.calculation(language, name, [], local=False)["files"]:
        return "unknown"
    state = cascade_observer.forecast(name, case["public"], True).state
    if state == "unknown" or any(args[2] >= 0 for _,args,_ in case["public"]):
        return "unknown"
    return state


def experiment(stand, language, library):
    history = memory.Library(library, language, form=memory.DISCOUNT)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        seed = bench.workspace(stand, root / "seed")
        book = project_lessons.Book(seed, project_lessons.scope("audit", language))
        for name, rows in (("delivery", [(12,3,2), (24,4,3), (11,2,3)]),
                           ("price", [(10,4,2), (15,2,3), (9,3,1)])):
            report, _ = bench.run(seed, language, order(language, name, rows), "teach")
            if report["status"] != "verified" or report.get("lesson_write") != "saved":
                raise RuntimeError("Не подтверждён источник")
        path = book.home / book.file
        original = path.read_bytes()

        def run(case, label, data, review=True):
            folder = bench.workspace(stand, root / case["name"] / label)
            saved = folder / ".stand" / book.file
            saved.write_bytes(data)
            result, _ = bench.run(folder, language, case, "consult", self_correct=review)
            return result, saved.read_bytes()

        # Для q = a // b и отрицательного c произведение двух одиночных
        # эффектов может совпасть с целью, хотя сама пара ей противоречит.
        # Сначала проверяем обе версии исполнения на одинаковой книге.
        signals = {}
        for tag, rows in (("rate", [(2,2,2), (6,3,6), (18,3,4)]),
                          ("cost", [(12,4,12), (20,5,20), (10,2,3)])):
            case = order(language, tag, rows, single=True)
            plain, changed = run(case, "plain", original, False)
            checked, kept = run(case, "review", original)
            signals[tag] = history.observe(classify(language, case), case["public"], plain, checked)
            if signals[tag] == "prevented" and kept != original:
                raise RuntimeError("Пересмотр изменил книгу")
            if tag == "rate":
                if (plain["status"] != "verified" or plain.get("lesson_write") != "refuted"
                        or not plain.get("lesson_id") or not any(
                            r["reason"] == "lesson" and r["matched"] is False for r in plain.get("relays", ()))):
                    raise RuntimeError("Нет открытого опровержения при верной выдаче")
                blocked = changed
                restored = cascade_recovery.restored_copy(
                    stand, root, language, changed, plain["lesson_id"], original)

        # Второй заказ получает только книгу из первого. Отделяем цену
        # опровержения от цены дополнительной пробы в первом заказе.
        for tag, rows in (("invoice", [(18,3,4), (20,4,2), (14,2,3)]),
                          ("subtotal", [(21,3,2), (32,4,3), (17,2,2)])):
            case = order(language, tag, rows)
            keep, _ = run(case, "keep", blocked)
            remove, _ = run(case, "remove", restored)
            signals[tag] = history.observe(classify(language, case), case["public"], keep, remove)

        first = order(language, "allowance", [(30,6,30), (42,7,42), (16,4,3)], single=True)
        second = order(language, "charge", [(36,6,5), (16,2,3), (12,4,2)])
        advice = {case["name"]: memory.advise(history.rows, classify(language, case), case["public"])
                  for case in (first, second)}
        # Обе рекомендации зафиксированы до первой пробы. Воспроизводим
        # три пути, чтобы не считать предотвращённый отказ дважды.
        plain, damaged = run(first, "plain", original, False)
        checked, retained = run(first, "review", original, advice["allowance"]["action"] == "review")
        before, _ = run(second, "before", damaged)
        after, _ = run(second, "after", retained)
        repaired = damaged
        if advice["charge"]["action"] == "restore" and plain.get("lesson_id"):
            repaired = cascade_recovery.restored_copy(stand, root / "late", language, damaged,
                                                       plain["lesson_id"], original)
        late, _ = run(second, "late", repaired)

        def compare(left, right):
            result = lesson_audit.comparison(left, right)
            return dict(outcome=result["outcome"], trials=result["trials"], status=result["status"],
                        decisions=[left.get("lesson_decision"), right.get("lesson_decision")])

        test = dict(first=compare(plain, checked), next=compare(before, after), late=compare(before, late),
                    open_refuted=plain.get("lesson_write") == "refuted" and any(
                        r["reason"] == "lesson" and r["matched"] is False for r in plain.get("relays", ())),
                    preserved=retained == original)
        if path.read_bytes() != original:
            raise RuntimeError("Изменилась книга источников")
        return dict(language=language, signals=signals, advice=advice, test=test, write=history.commit())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    parser.add_argument("--library", type=Path, required=True)
    print(json.dumps(experiment(**vars(parser.parse_args())), ensure_ascii=False, indent=2))
