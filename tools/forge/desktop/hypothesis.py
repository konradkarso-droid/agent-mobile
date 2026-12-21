"""P04. Один открытый пример двух функций. Исполнение только на подготовленном стенде."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess

import interface_check
import mixed
import project


def prepare(manifest, contract, controls, number=None):
    """Фиксируем прогноз до наблюдения. Контроль не участвует в выборе примера."""
    snapshot = project.read_snapshot(manifest, contract)
    name, files, sources, spec = snapshot
    if project.describe(name, files, sources)[1] != spec["revision"]:
        raise ValueError("Исходник изменился")
    visible = spec["examples"]
    if number is None:
        number = next((i for i, (args, _) in enumerate(visible, 1) if "" in args), 1)
    if type(number) is not int or not 1 <= number <= len(visible):
        raise ValueError("Нет такого открытого примера")
    args, expected = visible[number - 1]
    digest = interface_check.digest(spec)
    control = mixed.read_controls(controls)
    mixed.cases(snapshot, digest, control)
    # Отпечаток связывает выбор с данными, сам по себе прав не даёт.
    binding = json.dumps(["P04", digest, number, control], sort_keys=True).encode()
    plan = dict(status="planned", revision=spec["revision"], contract=digest, example=number,
                inputs=args, expected=expected, plan=hashlib.sha256(binding).hexdigest())
    return snapshot, control, plan


def probe(root, manifest, contract, controls, number, confirmed, allowed):
    """Допуск предоставляет вызывающая сторона. Отзыв отбрасывает и частичный результат."""
    if not allowed():
        return dict(status="revoked")
    snapshot, control, plan = prepare(manifest, contract, controls, number)
    if confirmed != plan["plan"]:
        return dict(status="stale")
    name, files, sources, spec = snapshot

    def stop():
        if not allowed():
            return dict(status="revoked")
        try:
            if project.read_snapshot(manifest, contract) != snapshot or mixed.read_controls(controls) != control:
                return dict(status="stale")
        except (OSError, ValueError):
            return dict(status="stale")
        if not allowed():
            return dict(status="revoked")
        return None

    inspection = project.inspect_snapshot(*snapshot)
    if inspection["status"] != "declarations_match":
        return dict(status="precondition", reason=inspection["status"])
    if reason := stop():
        return reason
    try:
        boundary = mixed.checked_boundary(root)
    except (OSError, ValueError, RuntimeError):
        return dict(status="blocked")
    if boundary is None:
        return dict(status="blocked")

    visible = spec["examples"]
    chosen = plan["example"] - 1
    ordered = [visible[chosen], *visible[:chosen], *visible[chosen + 1:]]
    answers = {lang: [] for lang in interface_check.LANGUAGES}
    # Другой процесс для контроля. Значения из него не могут попасть в
    # публикуемое наблюдение, даже если функция возвращает чужой вход.
    for batch in (ordered, control["examples"]):
        for lang in answers:
            if reason := stop():
                return reason
            values = mixed.execute(boundary, lang, spec[lang], sources,
                                   [row for row, _ in batch], spec["output"])
            if isinstance(values, dict):
                return stop() or values
            answers[lang].extend(values)
    if reason := stop():
        return reason
    score = mixed.score(ordered + control["examples"], answers, len(ordered))
    observed = {lang: values[0] for lang, values in answers.items()}
    matches = {lang: value == plan["expected"] for lang, value in observed.items()}
    # Это наблюдение о полезности проверки. В нём нет кода, имён или самих значений.
    candidate = dict(input_types=spec["inputs"], output_type=spec["output"],
                     empty_text="" in plan["inputs"], matched=matches,
                     control_passed={lang: score["control"][lang] == score["control"]["total"]
                                     for lang in answers})
    return {**plan, **score, "observed": observed, "candidate": candidate}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--contract", required=True)
    parser.add_argument("--controls", type=Path, required=True)
    parser.add_argument("--example", type=int)
    parser.add_argument("--stand", type=Path)
    parser.add_argument("--confirm")
    args = parser.parse_args()
    if (args.stand is None) != (args.confirm is None):
        parser.error("Для запуска нужны и --stand, и --confirm с отпечатком рассмотренного плана")
    inputs = args.manifest, args.contract, args.controls, args.example
    try:
        if args.stand is None:
            result = prepare(*inputs)[2]
        else:
            # Местное явное поручение оператора действует только на этот запуск.
            result = probe(args.stand, *inputs, args.confirm, allowed=lambda: True)
    except subprocess.TimeoutExpired:
        result = dict(status="timeout")
    except (OSError, ValueError, RuntimeError):
        result = dict(status="rejected")
    print(json.dumps(result, sort_keys=True))
    return 0 if result["status"] in ("planned", "passed") else 1


if __name__ == "__main__":
    raise SystemExit(main())
