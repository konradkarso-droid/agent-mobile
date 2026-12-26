"""Масштабы отрицательного опыта на стенде. Путь опровержения известен,
конкретная причина в старой книге не записана. Обобщаем только различия,
без которых опровержение в данном семействе было бы невозможно."""
from dataclasses import dataclass
from fractions import Fraction

from task_lessons import shortcut
from task_review import answers, compatible
from task_scale import Code, FUNCTIONS, POSITIONS, validate


@dataclass(frozen=True)
class Risk:
    task: str
    local: tuple
    gaps: frozenset
    chance: Fraction


def describe(small, wide, facts):
    """Сравниваем все объяснения короткого кода со всеми совместимыми
    опровержениями. Оставляем позицию, только если значения двух групп
    не пересекаются. Даже такая позиция не доказывает причину сбоя прибора."""
    if small.task != wide.task or small.domain & wide.domain != small.domain:
        raise ValueError("Разные задачи или несовместимые словари")
    old = compatible(small, facts)
    left = compatible(wide, facts)
    labels = answers(small, old)
    if len(labels) != 1 or len(answers(wide, left)) < 2:
        return None
    predicted = labels.pop()
    rivals = [k for k in left if wide.labels[k] != predicted]
    read = dict(facts)
    gaps = set()
    for i in POSITIONS:
        if i not in read and {small.table[k][i] for k in old}.isdisjoint(
                wide.table[k][i] for k in rivals):
            gaps.add((FUNCTIONS[i // 3], i % 3))

    # В опыте снимается только гарантия состава правил доставки. Из
    # локального кода убираем бонус, сохраняя значение каждого известного бита.
    local = tuple((i, read[i]) for i in range(3) if i in read)
    # Отдельный соперник без памяти. Условная доля вариантов, в которых
    # один следующий ответ даст определённый и отличный от исходного итог.
    i = wide.questions[left][0]
    gain = 0
    for bit in (False, True):
        group = [k for k in left if wide.table[k][i] == bit]
        outcomes = answers(wide, group)
        if len(outcomes) == 1 and predicted not in outcomes:
            gain += len(group)
    return Risk(small.task, local, frozenset(gaps), Fraction(gain, len(left)))


def leaves(model, left, facts=(), bits=0):
    """Пути исходного дерева восстанавливаются по прогнозам. Новых
    наблюдений для распаковки отпечатков из книги не требуется."""
    if left not in model.questions:
        yield Code(model.task, model.domain, len(facts), bits), facts
        return
    i = model.questions[left][0]
    for bit in (False, True):
        group = tuple(k for k in left if model.table[k][i] == bit)
        yield from leaves(model, group, facts + ((i, bit),), 2 * bits + int(bit))


class Warnings:
    """Один снимок на серию. Разные масштабы одного случая не голосуют
    друг за друга. Совпадение влияет только на очерёдность уточнения."""
    def __init__(self, boards, models):
        self.boards = boards
        self.models = dict(models)
        if len({(b.domain, w.domain) for b, w in self.models.values()}) != 1:
            raise ValueError("Нужна одна область словаря для всех задач")
        self.risks = set()
        for name, (base, wide) in self.models.items():
            if name != base.task or name != wide.task:
                raise ValueError("Неверная привязка задачи")
            for code, facts in leaves(base, base.root):
                if shortcut(code) in boards.warnings:
                    risk = describe(base, wide, facts)
                    if risk is not None:
                        self.risks.add(risk)

    def scores(self, model, scopes, first):
        """Из текущего дела доступны только ответы до уточнения."""
        base, wide = self.models[model.task]
        if base.domain & model.domain != base.domain or model.domain & wide.domain != model.domain:
            raise ValueError("Несовместимая область переноса")
        validate(scopes)
        if first.status != "READY":
            return None
        by_scope = {r.trace.scope: r for r in first.receipts}
        if (any(s.project != "shipping" for s in scopes) or
                model.run(scopes, by_scope.get) != first):
            raise ValueError("Нельзя воспроизвести код по квитанциям")
        risk = describe(model, wide, tuple((scopes.index(r.trace.scope), r.value)
                                          for r in first.receipts))
        if risk is None:
            return None
        exact = self.boards.warned(base, scopes, first.receipts)
        same = [r for r in self.risks if r.task == risk.task]
        local = bool(risk.local) and any(r.local == risk.local for r in same)
        feature = any(r.gaps & risk.gaps for r in same)
        across = any(r.gaps & risk.gaps for r in self.risks)
        cascade = max(4 * exact, 3 * local, 2 * feature, int(across))
        levels = dict(exact=int(exact), local=int(local), feature=int(feature),
                      across=int(across), task=int(bool(same)), cascade=cascade)
        # Отдельно измеряем вклад каждого масштаба при равном прогнозе.
        ties = {"forecast_" + key: (risk.chance, rank) for key, rank in levels.items()}
        return dict(uniform=0, **levels, forecast=risk.chance, **ties)
