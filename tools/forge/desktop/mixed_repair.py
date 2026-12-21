"""Одна замена выражения по открытым примерам. Нет чтения проекта, контроля и вызовов модели."""

from dataclasses import dataclass
import json
import re

# Как в FileRepair, все байты вне выражения принадлежат исходнику.
# Только одно объявление и однострочное выражение после допуска исполнителем.
_NAME = r"[A-Za-z_][A-Za-z_0-9]*"
_HEAD = {
    "kotlin": rf"fun[ \t]+(?P<name>{_NAME})\s*\(\s*(?P<arg>{_NAME})\s*:\s*(?P<t>String|Boolean)"
              r"\s*\)\s*:\s*(?P=t)\s*=\s*",
    "python": rf"def[ \t]+(?P<name>{_NAME})\s*\(\s*(?P<arg>{_NAME})\s*:\s*(?P<t>str|bool)"
              r"\s*\)\s*->\s*(?P=t)\s*:\s*return[ \t]+",
}
_PAIR_HEAD = {
    "kotlin": rf"fun[ \t]+(?P<name>{_NAME})\s*\(\s*(?P<arg>{_NAME})\s*:\s*String\s*,"
              rf"\s*(?P<other>{_NAME})\s*:\s*String\s*\)\s*:\s*(?P<t>String|Boolean)\s*=\s*",
    "python": rf"def[ \t]+(?P<name>{_NAME})\s*\(\s*(?P<arg>{_NAME})\s*:\s*str\s*,"
              rf"\s*(?P<other>{_NAME})\s*:\s*str\s*\)\s*->\s*(?P<t>str|bool)\s*:\s*return[ \t]+",
}


def locate(examples, answers):
    """Только одна сторона ошибается. Номер различающего примера начинается с нуля."""
    wrong = {}
    for language, values in answers.items():
        for i, (_, expected) in enumerate(examples):
            if values[i] != expected:
                wrong[language] = i
                break
    return wrong


@dataclass(frozen=True)
class Question:
    inputs: tuple[str, ...]


# Общие выражения для Kotlin и Python. В шаблон подставляются только имена параметров.
_RULES = {
    str: (("{0}", lambda a, b: a), ("{1}", lambda a, b: b)),
    bool: (("{0} == {1}", lambda a, b: a == b),
           ("{0} != {1}", lambda a, b: a != b),
           ('{0} == ""', lambda a, b: a == ""),
           ('{0} != ""', lambda a, b: a != ""),
           ('{1} == ""', lambda a, b: b == ""),
           ('{1} != ""', lambda a, b: b != "")),
}


def pair(examples):
    kind = type(examples[0][1])
    if any(len(row) != 2 or any(type(v) is not str for v in row) or type(answer) is not kind
           for row, answer in examples):
        return None
    options = [(pattern, rule) for pattern, rule in _RULES.get(kind, ())
               if all(rule(*row) == answer for row, answer in examples)]
    if len(options) == 1:
        return options[0][0]
    if not options or len(examples) >= 16:
        return None
    # Все сочетания равенства и пустоты. Максимизируем гарантированное число
    # исключённых правил. Уже виденный вход даёт всем один ответ и нулевой выигрыш.
    best, question = 0, None
    for row in (("x", "y"), ("", "x"), ("x", ""), ("x", "x"), ("", "")):
        answers = [rule(*row) for _, rule in options]
        removed = len(options) - max(answers.count(v) for v in set(answers))
        if removed > best:
            best, question = removed, Question(row)
    return question


def frame(examples):
    # В ответе для самого длинного входа проверяем все вхождения, в том числе перекрывающиеся.
    if len(examples) < 2:
        return None
    (anchor,), answer = max(examples, key=lambda pair: len(pair[0][0]))
    if not anchor:
        return None
    result = None
    for pos in range(len(answer) - len(anchor) + 1):
        if not answer.startswith(anchor, pos):
            continue
        left, right = answer[:pos], answer[pos + len(anchor):]
        if all(left + value + right == expected for (value,), expected in examples):
            if result is not None:
                # При двух разных позициях вставки более ранняя позиция даёт
                # первый знак аргумента, а у поздней там ещё исходный текст.
                # Меняем первый знак. Это различает сразу все допустимые позиции.
                # Оставляем место для новой пары в контракте из 16 примеров.
                if len(examples) >= 16:
                    return None
                return Question(("y" if anchor.startswith("x") else "x",))
            result = left, right
    return result


def template(language, arg, left, right):
    if not left and not right:
        return arg

    def literal(text):
        # Экранируем даже знаки интерполяции из открытых данных.
        if language == "python":
            quoted = json.dumps(text, ensure_ascii=False)[1:-1]
            return quoted.replace("{", "{{").replace("}", "}}")
        return "".join(r"\u000c" if c == "\f" else r"\$" if c == "$" else
                       json.dumps(c, ensure_ascii=False)[1:-1] for c in text)

    if language == "python":
        return 'f"' + literal(left) + "{" + arg + "}" + literal(right) + '"'
    return '"' + literal(left) + "${" + arg + "}" + literal(right) + '"'


def propose(language, name, source, examples):
    if not examples or len(examples) > 16:
        return None
    arity = len(examples[0][0])
    if arity not in (1, 2):
        return None
    head = _HEAD if arity == 1 else _PAIR_HEAD
    code = source.decode("utf-8")
    match = re.fullmatch(r"\ufeff?\s*" + head[language] + r"(?P<body>\S(?:[^\r\n]*\S)?)\s*", code)
    if not match or match["name"] != name:
        return None
    # Комментарии в теле и многострочные выражения требуют отдельного редактора.
    if any(marker in match["body"] for marker in (("#", ";") if language == "python" else ("//", "/*", ";"))):
        return None
    arg = match["arg"]
    kind = bool if match["t"] in ("Boolean", "bool") else str
    if any(len(row) != arity or type(answer) is not kind for row, answer in examples):
        return None
    if arity == 2:
        if arg == match["other"]:
            return None
        pattern = pair(examples)
        if pattern is None or isinstance(pattern, Question):
            return pattern
        expression = pattern.format(arg, match["other"])
    elif any(type(row[0]) is not kind for row, _ in examples):
        return None
    elif kind is bool:
        invert = {value != expected for (value,), expected in examples}
        if len(invert) != 1:
            return None
        expression = (("!" if language == "kotlin" else "not ") if invert.pop() else "") + arg
    else:
        parts = frame(examples)
        if parts is None or isinstance(parts, Question):
            return parts
        expression = template(language, arg, *parts)
    start, end = match.span("body")
    updated = (code[:start] + expression + code[end:]).encode()
    return updated if updated != source and len(updated) <= 8192 else None
