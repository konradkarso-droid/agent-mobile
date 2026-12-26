"""F33/P05. Разные контрольные цели при одних и тех же открытых строках.

Исполнитель выбирает только среда. В тесте это имитация, при прямом запуске
нужен подготовленный стенд. Не читаем и не меняем рабочую книгу.
"""
import argparse
import json
from pathlib import Path
import tempfile

from alexander_dialogue import Address, Conversation
import cascade_observer
import project_lessons
import transfer_audit as bench


def cases(language):
    shared = [(20, 4, 20, 100), (30, 5, 30, 180)]
    # Изменение первого входа на единицу не меняет частного, но меняет произведение.
    for target, answer in (("scale", 28), ("sum", 179)):
        yield target, bench.calculation(language, "pallets", shared + [(35, 5, 4, answer)])
    yield "next", bench.calculation(language, "storage", [
        (42, 3, 6, 132), (25, 4, 5, 105), (32, 3, 7, 103)])


def linked_case(language, name, rows):
    """Третий вход остаётся в объявлении, но снаружи повторяется делимое."""
    case = bench.calculation(language, name, rows)
    case["files"] = {path: text.replace("amount - c", "amount - a")
                     for path, text in case["files"].items()}
    return case


def linked_cases(language):
    public = [(12, 3, 7, 48), (6, 2, 9, 18)]
    for target, answer in (("scale", 108), ("sum", 72)):
        yield target, linked_case(language, "cartons", public + [(18, 3, 4, answer)])
    yield "next", dict(cases(language))["next"]


def linked_forecast(language, name, files, public):
    # Привязка по точной форме генератора. Переносить эту подстановку
    # на произвольный код или брать роли из совпадения чисел нельзя.
    if files != linked_case(language, name, [])["files"]:
        raise ValueError("Изменилась форма повторного входа")
    rows = [[target, [a, b, a], expected] for target, (a, b, _), expected in public]
    return cascade_observer.forecast(name, rows, False)


def scripted_reply(answer):
    """Один и тот же ответ проверяется при обеих скрытых целях."""
    owner = Address("desktop", "test", "repair", "owner")
    turns = []

    def post(route, message, text):
        turns.append(text)
        if route != owner or len(turns) > 2 or "cartons(12, 4, 7)" not in text:
            raise RuntimeError("Вопрос не относится к контрольной развилке")
        if len(turns) == 1 and any(x in text for x in ("36", "60", "18, 3, 4")):
            raise RuntimeError("В вопросе оказалась подсказка")
        if len(turns) == 2 and f"cartons(12, 4, 7) = {answer}" not in text:
            raise RuntimeError("Запрошено подтверждение другого примера")
        if not chat.reply(route, message, str(answer) if len(turns) == 1 else "Подтверждаю"):
            raise RuntimeError("Ответ не принят")

    chat = Conversation(owner, lambda who: who == owner, post, timeout=5)
    return chat, turns


def experiment(stand, language, *, linked=False):
    projects = dict((linked_cases if linked else cases)(language))
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        seed = bench.workspace(stand, root / "seed")
        for source in bench.sources(language):
            result, _ = bench.run(seed, language, source, "teach")
            if result["status"] != "verified" or result.get("lesson_write") != "saved":
                raise RuntimeError("Источник не подтверждён")
        book = project_lessons.Book(seed, project_lessons.scope("audit", language))
        path = book.home / book.file
        original = path.read_bytes()
        predictions = {}
        for key in ("scale", "sum"):
            job = projects[key]
            predictions[key] = (linked_forecast(language, job["name"], job["files"], job["public"])
                                if linked else bench.predict(language, job, False))

        def run(label, case, snapshot, review, chat=None):
            folder = bench.workspace(stand, root / label)
            saved = folder / ".stand" / book.file
            if snapshot is not None:
                saved.write_bytes(snapshot)
            report, ms = bench.run(folder, language, case, "consult" if snapshot is not None else None,
                                   self_correct=review, conversation=chat)
            return report, ms, saved.read_bytes() if snapshot is not None else None

        reference, _, _ = run("reference", projects["next"], original, True)
        if reference["status"] != "verified" or reference.get("lesson_decision") != "supported":
            raise RuntimeError("Эталон второго заказа не подтвердил перенос")
        rows = {}
        for key, prediction in predictions.items():
            replies = {"reply36": 36, "reply60": 60} if linked else {}
            for mode in ("plain", "hint", "warning", *replies):
                label = key + "-" + mode
                memory = original if mode != "plain" else None
                review = (mode == "warning" or mode in replies) and prediction.risk is True
                chat, turns = scripted_reply(replies[mode]) if mode in replies else (None, [])
                first, t1, snapshot = run(label, projects[key], memory, review, chat)
                if chat is not None and (len(turns) != 2 or first.get("before_answer") != 4):
                    raise RuntimeError("Уточнение пропущено или сделано вне развилки")
                second, t2, _ = run(label + "-next", projects["next"], snapshot, True)
                changed = snapshot != memory
                if second["status"] == "verified" and second["result"] != reference.get("result"):
                    raise RuntimeError("Результат второго заказа отличается от эталона")
                score = None
                if mode == "hint":
                    score = cascade_observer.observe(prediction, first, changed, second, reference)["score"]
                rows[label] = dict(status=[first["status"], second["status"]],
                                   trials=[first["trials"], second["trials"]], elapsed_ms=[t1, t2],
                                   changed=changed, lesson=first.get("lesson_write"),
                                   next_decision=second.get("lesson_decision"), score=score,
                                   extra_next=second["trials"] - reference["trials"])
        if path.read_bytes() != original:
            raise RuntimeError("Изменилась книга источников")
        return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    parser.add_argument("--linked", action="store_true", help="Повтор делимого в первом заказе")
    print(json.dumps(experiment(**vars(parser.parse_args())), indent=2))
