"""Журнал одного опыта F33 в закрытом временном каталоге проверяющего.

Номер доставки сохраняется у отправителя при повторе. Номер запуска
выдаётся на входе в доверенный обработчик, до его первого действия.
Обрыв после входа не позволяет судить, выполнилось ли само действие.
Журнал не исполняет задания и не разрешает повтор.
"""

from contextlib import closing, contextmanager
from dataclasses import dataclass
from pathlib import Path
import sqlite3
import uuid

from queue_mirror import Job, Receipt, Snapshot


@dataclass(frozen=True)
class Window:
    path: Path
    job: Job
    token: str

    @classmethod
    def create(cls, path: Path, job: Job):
        if not all((job.project, job.task, job.revision)):
            raise ValueError("Нет координат задания")
        path = path.absolute()
        path.touch(mode=0o600, exist_ok=False)
        window = cls(path, job, uuid.uuid4().hex)
        with window._transaction() as db:
            db.execute("""CREATE TABLE observation(
                token TEXT PRIMARY KEY, project TEXT, task TEXT, revision TEXT,
                starts INTEGER NOT NULL, finishes INTEGER NOT NULL, closed INTEGER NOT NULL
            ) STRICT""")
            db.execute("INSERT INTO observation VALUES (?, ?, ?, ?, 0, 0, 0)",
                       (window.token, job.project, job.task, job.revision))
            db.execute("""CREATE TABLE launches(
                seq INTEGER PRIMARY KEY, delivery TEXT UNIQUE NOT NULL, route TEXT NOT NULL,
                result INTEGER
            ) STRICT""")
        return window

    @contextmanager
    def _transaction(self, *, read=False):
        # Пропажа журнала после рестарта не должна создавать пустой снимок.
        uri = self.path.as_uri() + ("?mode=ro" if read else "?mode=rw")
        with closing(sqlite3.connect(uri, uri=True)) as db, db:
            db.execute("BEGIN" if read else "BEGIN IMMEDIATE")
            yield db

    def _read(self, db, *, writing=False):
        row = db.execute("SELECT token, project, task, revision, starts, finishes, closed FROM observation").fetchall()
        if len(row) != 1 or row[0][:4] != (self.token, self.job.project, self.job.task, self.job.revision):
            raise ValueError("Другое окно наблюдения")
        starts, finishes, closed = row[0][4:]
        if closed not in (0, 1) or (writing and closed):
            raise ValueError("Окно закрыто или повреждено")
        # Число входов и результатов сверяем отдельно от самих квитанций.
        # При удалении даже последней строки нельзя объявлять пропуск.
        actual = db.execute("SELECT count(*), count(result), min(seq), max(seq) FROM launches").fetchone()
        if actual != (starts, finishes, 1 if starts else None, starts or None):
            raise ValueError("Журнал запусков неполон")
        return starts, bool(closed)

    def enter(self, delivery: str, route: str) -> str | None:
        """Только вернувшийся после commit новый номер разрешает продолжить обработчик."""
        if not delivery or not route or type(delivery) is not str or type(route) is not str:
            raise ValueError("Нет номера доставки или пути")
        with self._transaction() as db:
            starts, _ = self._read(db, writing=True)
            prior = db.execute("SELECT route FROM launches WHERE delivery=?", (delivery,)).fetchone()
            if prior:
                if prior != (route,):
                    raise ValueError("Подмена пути прежней доставки")
                return None
            seq = starts + 1
            db.execute("INSERT INTO launches VALUES (?, ?, ?, NULL)", (seq, delivery, route))
            db.execute("UPDATE observation SET starts=?", (seq,))
            return f"{self.token}:{seq}"

    def finish(self, execution: str, result: int):
        if type(execution) is not str or type(result) is not int:
            raise ValueError("Нужны номер запуска и целый результат")
        token, _, number = execution.partition(":")
        if token != self.token or not number.isascii() or not number.isdecimal() or number.startswith("0"):
            raise ValueError("Запуск из другого окна или неверный номер")
        seq = int(number)
        with self._transaction() as db:
            self._read(db, writing=True)
            written = db.execute("UPDATE launches SET result=? WHERE seq=? AND result IS NULL", (result, seq))
            if written.rowcount != 1:
                raise ValueError("Нет открытого запуска")
            db.execute("UPDATE observation SET finishes=finishes+1")

    def close(self):
        """Только наблюдатель после остановки всех путей доставки, не таймер."""
        with self._transaction() as db:
            self._read(db, writing=True)
            db.execute("UPDATE observation SET closed=1")

    def snapshot(self) -> Snapshot:
        try:
            with self._transaction(read=True) as db:
                _, closed = self._read(db)
                receipts = tuple(Receipt(self.job, f"{self.token}:{seq}", route, result)
                                 for seq, route, result in db.execute(
                                     "SELECT seq, route, result FROM launches ORDER BY seq"))
            return Snapshot(self.job, receipts, closed, True)
        except (sqlite3.Error, ValueError, OSError):
            return Snapshot(self.job, (), False, False)
