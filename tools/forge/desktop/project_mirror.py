"""F33. Вопрос о пропуске или повторе шага в двух явно выбранных проектах.

Для каждого проекта заданы свой манифест, открытые проверки, отдельный
контроль и имя функции. Совпадение имени не требуется. До подтверждения
выполняется только разбор. Каждый процесс видит один проект и свои входы.
Вывод не содержит исходников, имён из образца или скрытых примеров.
"""

import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import re
import subprocess

import call_mirror
import integer_ops
import mixed
import repair_project as repair


@dataclass(frozen=True)
class Side:
    manifest: Path
    tests: Path
    controls: Path
    entry: str

    def read(self):
        return repair.read(self.manifest, self.tests, self.controls)

    def identity(self, data):
        return [data[-1], str(self.tests.resolve()), str(self.controls.resolve()), self.entry]


def goals(suite, entry):
    rows = {}
    for name, args, expected in suite:
        if name != entry:
            continue
        if len(args) != 1 or not integer_ops.int32(args[0]) or not integer_ops.int32(expected):
            raise ValueError("Для сравнения нужен один целый аргумент и целый ответ")
        rows[args[0]] = expected
    return rows


def path_kind(data, entry):
    _, files, sources, _, public, control, _ = data
    language = next(iter(files.values()))
    functions, _ = repair.analyze(language, sources, public + control)
    path, fn = functions[entry]
    lines = re.split(r"\r\n|\r|\n", sources[path].decode("utf-8-sig"))
    shape = call_mirror.shape(language, lines, fn)
    return shape["kind"] if shape else None


def review(reference, target, *, stand=None, confirm=None, allowed=lambda: True):
    if not allowed():
        return dict(status="revoked")
    if reference.manifest.parent.samefile(target.manifest.parent):
        raise ValueError("Укажите два проекта в разных каталогах")

    def read():
        left, right = reference.read(), target.read()
        token = repair.fingerprint(["F33-peer-1", reference.identity(left), target.identity(right)])
        return left, right, token

    left, right, token = read()
    if confirm is not None and confirm != token:
        return dict(status="stale")
    common = goals(left[4], reference.entry)
    # Не подбираем удачное пересечение постфактум. Разрешены разные имена
    # и порядок примеров, но открытые условия обеих сторон должны совпасть.
    if len(common) < 2 or common != goals(right[4], target.entry):
        return dict(status="different_tasks", initiative="owner",
                    question="Какое правило считать общим? Нужны хотя бы два одинаковых открытых примера.")
    for side, data in ((reference, left), (target, right)):
        if not goals(data[5], side.entry):
            return dict(status="no_control", initiative="owner",
                        question="Можно добавить отдельный контроль для каждой выбранной функции?")
    sample = path_kind(left, reference.entry)
    actual = path_kind(right, target.entry)
    if sample != "once" or actual is None:
        return dict(status="unsupported")
    if not allowed():
        return dict(status="revoked")
    if confirm is None:
        return dict(status="planned", plan=token, examples=len(common),
                    languages=[next(iter(data[1].values())) for data in (left, right)])
    if stand is None:
        return dict(status="blocked")

    def guard():
        if not allowed():
            raise repair.Stop("revoked")
        try:
            if read()[2] != token:
                raise repair.Stop("stale")
        except (ValueError, OSError, RecursionError):
            raise repair.Stop("stale")
        if not allowed():
            raise repair.Stop("revoked")

    checks = []

    def result(status, initiative, question=None, **facts):
        if question:
            facts["question"] = question
        return dict(status=status, initiative=initiative, checks=checks, **facts)

    def check(role, data, *, control=False):
        guard()
        suite = data[5] if control else data[4]
        values = repair.observe(boundary, next(iter(data[1].values())), data[2], suite)
        guard()
        if isinstance(values, dict):
            raise repair.Stop(values["status"])
        checks.append(role + (".control" if control else ".open"))
        return [i for i, (_, _, expected) in enumerate(suite) if repair.different(values[i], expected)]

    try:
        guard()
        boundary = mixed.checked_boundary(stand)
        if boundary is None:
            return dict(status="blocked")
        # Пока проверка своей программы даёт ответ, сохраняем инициативу.
        # Контроль нельзя использовать для подбора причины или правки.
        failed = check("target", right)
        direct = [i + 1 for i in failed if right[4][i][0] == target.entry]
        if failed:
            if len(direct) < 2:
                return result("insufficient", "owner",
                              "Можно показать два открытых примера сбоя именно у выбранной функции?")
        elif check("target", right, control=True):
            return result("control_only", "owner",
                          "Открытые примеры прошли. На каком новом открытом входе виден сбой?")

        # Прежде чем использовать аналогию, даём образцу опровергнуть её.
        if check("reference", left) or check("reference", left, control=True):
            return result("unverified_reference", "reference",
                          "Образец не прошёл свои проверки. Верно ли задано для него правило?")
        if not failed:
            return result("passed" if actual == sample else "alternative", "none")
        question = {
            "skip": "Не потерялся ли вызов шага перед возвратом входного значения?",
            "twice": "Не применяется ли один и тот же шаг второй раз к своему результату?",
            "once": "Порядок вызовов похож. Совпадает ли результат самого шага на этих входах?",
            "step": "Сохраняет ли прямое вычисление правило отдельного шага?",
        }[actual]
        return result("question", "target", question, examples=direct)
    except repair.Stop as stopped:
        return dict(status=str(stopped))
    except subprocess.TimeoutExpired:
        return dict(status="timeout")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("reference", "target"):
        parser.add_argument("--" + name, required=True, nargs=4,
                            metavar=("PROJECT", "TESTS", "CONTROLS", "FUNCTION"))
    parser.add_argument("--stand", type=Path)
    parser.add_argument("--confirm")
    args = parser.parse_args()

    def side(items):
        return Side(*map(Path, items[:3]), items[3])

    try:
        result = review(side(args.reference), side(args.target), stand=args.stand, confirm=args.confirm)
    except (ValueError, OSError, RecursionError, RuntimeError):
        result = dict(status="unavailable")
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result["status"] in ("planned", "question", "passed", "alternative") else 1


if __name__ == "__main__":
    raise SystemExit(main())
