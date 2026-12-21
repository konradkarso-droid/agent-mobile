"""Сверка двух объявлений с независимым описанием. Только синтаксис.
Доступ к файлам уже ограничен снимком. Значения из примеров не выходят в отчёт.
"""

import hashlib
import json
import re


TYPES = {"text": str, "boolean": bool}
LANGUAGES = ("kotlin", "python")


def validate(spec, project, files):
    fields = {"project", "revision", *LANGUAGES, "inputs", "output", "examples"}
    if not isinstance(spec, dict) or set(spec) != fields or spec["project"] != project:
        raise ValueError("Другой проект или неверные поля контракта")
    if not isinstance(spec["revision"], str) or not re.fullmatch("[0-9a-f]{64}", spec["revision"]):
        raise ValueError("Укажите редакцию из отчёта проекта")
    for language in LANGUAGES:
        target = spec[language]
        if not (isinstance(target, dict) and set(target) == {"path", "name"}
                and isinstance(target["path"], str) and files.get(target["path"]) == language
                and isinstance(target["name"], str) and target["name"].strip()
                and target["name"].isprintable()):
            raise ValueError(f"{language} — укажите выбранный файл и функцию")

    inputs, output, examples = spec["inputs"], spec["output"], spec["examples"]
    if not (isinstance(inputs, list) and all(isinstance(t, str) and t in TYPES for t in inputs + [output])):
        raise ValueError("Поддерживаются только text и boolean")
    if not isinstance(examples, list) or not 1 <= len(examples) <= 16:
        raise ValueError("Нужно от 1 до 16 примеров")
    seen = set()
    for i, example in enumerate(examples, 1):
        if not (isinstance(example, list) and len(example) == 2 and isinstance(example[0], list)
                and len(example[0]) == len(inputs)
                and all(type(v) is TYPES[t] for v, t in zip(example[0], inputs))
                and type(example[1]) is TYPES[output]):
            raise ValueError(f"Пример {i} не соответствует объявленным типам")
        key = tuple(example[0])
        if key in seen:
            raise ValueError(f"Пример {i} повторяет уже заданный вход")
        seen.add(key)


def digest(spec):
    return hashlib.sha256(json.dumps(spec, sort_keys=True).encode()).hexdigest()


def compare(spec, entries):
    expected = spec["inputs"] + [spec["output"]]
    checks = {}
    files = {f["path"]: f for f in entries}
    for language in LANGUAGES:
        target = spec[language]
        item = files[target["path"]]
        check = checks[language] = dict(target)
        if item["status"] != "parsed":
            check["status"] = item["status"]
            continue
        hits = [f for f in item["functions"] if f["name"] == target["name"]]
        if len(hits) != 1:
            check["status"] = "ambiguous" if hits else "missing"
            continue
        fn = hits[0]
        check["line"] = fn["line"]
        signature = fn["signature"]
        if signature is None:
            check["status"] = "unsupported"
            continue
        check.update(inputs=signature[:-1], output=signature[-1],
                     status="match" if signature == expected else "mismatch")
    return dict(sha256=digest(spec),
                inputs=spec["inputs"], output=spec["output"], examples=len(spec["examples"]),
                checks=checks, executed=False)
