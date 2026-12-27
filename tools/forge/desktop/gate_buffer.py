"""Опыт D02. У одного получателя на руках часть открытых квитанций.
Здесь проверяется достаточность для вопроса в полном словаре P06.
Источник и маршрут задаёт доверенный стенд. Сети и разрешений на запуск нет.
"""
from dataclasses import dataclass

from source_check import Receipt, Trace
from task_review import answers, compatible
from task_scale import POSITIONS, Result, identifier, valid_receipt, validate


@dataclass(frozen=True)
class Route:
    order: str
    sender: str
    receiver: str
    generation: int

    def __post_init__(self):
        if (not all(identifier(x) for x in (self.order, self.sender, self.receiver))
                or type(self.generation) is not int or self.generation < 1):
            raise ValueError("Нужны заказ, Врата обеих сторон и номер назначения ведущего")


class Buffer:
    """До шести целых квитанций на одно назначение и редакцию проекта.
    Вопросы к этим же наблюдениям могут быть разными. При смене ведущего
    проверяющий создаёт другой буфер. Перенос прав отсюда невозможен.
    """

    def __init__(self, route, scopes):
        if not isinstance(route, Route):
            raise ValueError("Нет адреса")
        validate(scopes)
        self.route = route
        self.scopes = tuple(scopes)
        self._data = {}
        self.stop = None

    def receive(self, route, r):
        if route != self.route:
            return "FOREIGN"
        if self.stop:
            return self.stop
        if not isinstance(r, Receipt) or not isinstance(r.trace, Trace):
            return "INVALID"
        if r.trace.scope not in self.scopes:
            return "OUT_OF_SCOPE"
        i = self.scopes.index(r.trace.scope)
        if not valid_receipt(r, self.scopes[i], ()):
            return "INVALID"
        if self._data.get(i) == r:
            return "REPEAT"
        if i in self._data or any(old.trace.packet == r.trace.packet for old in self._data.values()):
            self.stop = "CONFLICT"
            return self.stop
        self._data[i] = r
        return "STORED"

    def cancel(self):
        self._data.clear()
        self.stop = "CANCELLED"

    def read(self, scope):
        if not self.stop:
            return self._data.get(self.scopes.index(scope))
        return None

    def plan(self, model, *, keep_order=True):
        """Состояние и следующая недостающая позиция. Выбор зависит только
        от видимых показаний. READY отдаётся лишь на последующую сверку.
        Порядок прихода пакетов не должен менять основание для Суда.
        """
        if self.stop:
            return Result(self.stop, None, ()), None
        if len(model.table) != 2 ** len(POSITIONS):
            raise ValueError("Для достаточности нужен полный словарь")
        log = tuple(self._data[i] for i in POSITIONS if i in self._data)
        left = compatible(model, [(i, r.value) for i, r in self._data.items()])
        if not left:
            return Result("CONFLICT", None, log), None
        possible = answers(model, left)
        if len(possible) == 1:
            return Result("READY", possible.pop(), log), None
        if keep_order:
            # Останавливаемся по всем известным показаниям. Чтобы следующий
            # шаг не удлинял исходную ветвь, идём по ней до первой пустоты.
            missing = []

            def read(scope):
                r = self.read(scope)
                if r is None:
                    missing.append(self.scopes.index(scope))
                return r

            if model.run(self.scopes, read).status != "MISSING" or len(missing) != 1:
                raise ValueError("Разошлись условия остановки")
            index = missing[0]
        else:
            index = model.questions[left][0]
        if index in self._data:
            raise ValueError("Запрошено уже известное показание")
        return Result("MISSING", None, log), index
