"""Локальная цепочка Врат. Журнал в закрытом каталоге стенда.
Сохраняет текст до передачи и подтверждение после приёма. Повтор
доставки не даёт прав повторять действие. Сети и исполнения здесь нет.
"""
from contextlib import closing, contextmanager
from dataclasses import dataclass
import json
from pathlib import Path
import sqlite3
from uuid import uuid4

from gate_buffer import Route
from task_scale import identifier


@dataclass(frozen=True)
class Packet:
    route: Route
    text: str

    def __post_init__(self):
        if not isinstance(self.route, Route) or type(self.text) is not str or not self.text.strip():
            raise ValueError("Нужны адрес и непустой текст")


@dataclass(frozen=True)
class Trail:
    stops: tuple
    received: tuple
    pending: Packet | None
    origin_generation: int
    resumed_from: tuple | None

    @property
    def source(self):
        return self.received[0]

    @property
    def complete(self):
        return len(self.received) == len(self.stops)


def _stops(names):
    if (type(names) not in (tuple, list) or len(names) < 2 or not all(identifier(n) for n in names)
            or "owner" in names or len(set(names)) != len(names)):
        raise ValueError("Нужны разные имена этапов")
    return tuple(names)


@dataclass(frozen=True)
class Bridge:
    path: Path
    order: str

    @classmethod
    def create(cls, path, stops, text):
        """Путь и исходное поручение задаёт доверенный вызывающий код."""
        names = _stops(stops)
        window = cls(path.absolute(), uuid4().hex)
        first = Packet(Route(window.order, "owner", names[0], 1), text)
        window.path.touch(mode=0o600, exist_ok=False)
        with window._transaction(True) as db:
            db.execute("CREATE TABLE task(id TEXT PRIMARY KEY, stops TEXT NOT NULL, current INTEGER) STRICT")
            db.execute("INSERT INTO task VALUES (?, ?, 1)", (window.order, json.dumps(names)))
            db.execute("""CREATE TABLE branch(
                generation INTEGER PRIMARY KEY, origin INTEGER NOT NULL, parent INTEGER,
                through INTEGER, size INTEGER NOT NULL, last_accepted INTEGER NOT NULL) STRICT""")
            db.execute("INSERT INTO branch VALUES (1, 1, NULL, NULL, 1, 0)")
            db.execute("""CREATE TABLE hop(
                generation INTEGER NOT NULL, pos INTEGER NOT NULL, body TEXT NOT NULL,
                accepted INTEGER NOT NULL CHECK(accepted IN (0, 1)),
                PRIMARY KEY(generation, pos)) STRICT""")
            db.execute("INSERT INTO hop VALUES (1, 0, ?, 1)", (first.text,))
        return window

    @contextmanager
    def _transaction(self, write=False):
        uri = self.path.as_uri() + ("?mode=rw" if write else "?mode=ro")
        with closing(sqlite3.connect(uri, uri=True)) as db, db:
            db.execute("BEGIN IMMEDIATE" if write else "BEGIN")
            yield db

    def _load(self, db, generation=None):
        task = db.execute("SELECT id, stops, current FROM task").fetchall()
        if len(task) != 1 or task[0][0] != self.order:
            raise ValueError("Чужая задача")
        stops = _stops(json.loads(task[0][1]))
        if generation is None:
            generation = task[0][2]
        if type(generation) is not int or generation < 1:
            raise ValueError("Нет редакции")
        header = db.execute("SELECT origin, parent, through, size, last_accepted FROM branch "
                            "WHERE generation=?", (generation,)).fetchone()
        if not header:
            raise ValueError("Не найдена ветка")
        origin, parent, through, size, last = header
        received, pending = [], None
        for pos, body, accepted in db.execute(
                "SELECT pos, body, accepted FROM hop WHERE generation=? ORDER BY pos", (generation,)):
            if pending or pos != len(received) or pos >= len(stops):
                raise ValueError("Разрыв цепочки")
            sender = stops[pos-1] if pos else "owner"
            packet = Packet(Route(self.order, sender, stops[pos], generation), body)
            if accepted:
                received.append(packet)
            else:
                pending = packet
        if not received:
            raise ValueError("Нет исходного поручения")
        if len(received) != last+1 or len(received)+int(pending is not None) != size:
            raise ValueError("Потеряно сохранение или подтверждение")
        return Trail(stops, tuple(received), pending, origin,
                     None if parent is None else (parent, through))

    def history(self, generation=None):
        with self._transaction() as db:
            return self._load(db, generation)

    def revise(self, source, text):
        """Только явный полный текст от автора. Промежуточный пересказ
        остаётся на своём этапе. Старую редакцию можно читать отдельно."""
        with self._transaction(True) as db:
            trail = self._load(db)
            if source != trail.source:
                raise ValueError("Задача уже изменилась")
            version = source.route.generation + 1
            first = Packet(Route(self.order, "owner", trail.stops[0], version), text)
            db.execute("UPDATE task SET current=?", (version,))
            db.execute("INSERT INTO branch VALUES (?, ?, NULL, NULL, 1, 0)", (version, version))
            db.execute("INSERT INTO hop VALUES (?, 0, ?, 1)", (version, first.text))
            return first

    def resume(self, trail, after):
        """Сохраняем старую попытку. Новая продолжает подтверждённую часть
        с тем же первоисточником. Хвост и незавершённый пакет не мигрируют."""
        with self._transaction(True) as db:
            if trail != self._load(db) or after not in trail.received:
                raise ValueError("Нет такого подтверждённого перехода в текущей попытке")
            index = trail.received.index(after)
            if index == len(trail.stops)-1:
                raise ValueError("После ответа нет следующего этапа")
            old = trail.source.route.generation
            new = old + 1
            db.execute("UPDATE task SET current=?", (new,))
            db.execute("INSERT INTO branch VALUES (?, ?, ?, ?, ?, ?)",
                       (new, trail.origin_generation, old, index, index+1, index))
            db.execute("INSERT INTO hop SELECT ?, pos, body, accepted FROM hop "
                       "WHERE generation=? AND pos<=?", (new, old, index))
            return self._load(db).received[-1]

    def prepare(self, previous, text):
        """Отправитель предъявляет полученный пакет. Пока нет подтверждения,
        допустима только повторная передача того же содержимого."""
        with self._transaction(True) as db:
            trail = self._load(db)
            if trail.complete or previous != trail.received[-1]:
                raise ValueError("Нет продолжения с этого этапа")
            i = len(trail.received)
            generation = previous.route.generation
            packet = Packet(Route(self.order, trail.stops[i-1], trail.stops[i], generation), text)
            if trail.pending:
                if trail.pending != packet:
                    raise ValueError("Другой пакет уже ждёт приёма")
                return trail.pending
            db.execute("INSERT INTO hop VALUES (?, ?, ?, 0)", (generation, i, packet.text))
            db.execute("UPDATE branch SET size=size+1 WHERE generation=?", (generation,))
            return packet

    def accept(self, packet):
        with self._transaction(True) as db:
            trail = self._load(db)
            if packet in trail.received[1:]:
                return "REPEAT"
            if trail.pending is None or packet != trail.pending:
                return "REJECT"
            changed = db.execute("UPDATE hop SET accepted=1 WHERE generation=? AND pos=? AND accepted=0",
                                 (packet.route.generation, len(trail.received)))
            if changed.rowcount != 1:
                raise ValueError("Не удалось подтвердить приём")
            db.execute("UPDATE branch SET last_accepted=last_accepted+1 WHERE generation=?",
                       (packet.route.generation,))
            return "STORED"

    def reserve_trial(self, trail):
        """Первая попытка в отдельной таблице. Запись резерва не является
        переходом. Таблица создаётся и для ранее начатых журналов."""
        with self._transaction(True) as db:
            if self._load(db) != trail:
                return "STALE"
            db.execute("""CREATE TABLE IF NOT EXISTS trial(
                origin INTEGER PRIMARY KEY, generation INTEGER NOT NULL,
                pos INTEGER NOT NULL, status TEXT, body TEXT) STRICT""")
            count = db.execute("INSERT INTO trial VALUES (?, ?, ?, NULL, NULL) "
                               "ON CONFLICT(origin) DO NOTHING",
                               (trail.origin_generation, trail.source.route.generation,
                                len(trail.received))).rowcount
            return "RESERVED" if count else "SPENT"

    def record_trial(self, trail, status, text):
        """Квитанция пробного хода никогда не попадает в hop. Смена редакции
        или переход во время расчёта лишают результат даже пробной силы."""
        with self._transaction(True) as db:
            if self._load(db) != trail:
                return False
            return db.execute("""UPDATE trial SET status=?, body=?
                WHERE origin=? AND generation=? AND pos=? AND status IS NULL""",
                              (status, text, trail.origin_generation,
                               trail.source.route.generation, len(trail.received))).rowcount == 1
