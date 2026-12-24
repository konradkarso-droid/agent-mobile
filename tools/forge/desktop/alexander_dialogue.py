"""Локальная беседа Александра для одного ремонта F33.

Адрес и автора устанавливает доверенный обработчик входящих сообщений.
Из текста реплики их не извлекаем. Ответ на вопрос и согласие продолжить
направлены на разные сообщения. Кандидаты остаются внутри repair_project.
"""

from dataclasses import dataclass
import re
from threading import Condition
from time import monotonic
import uuid

import integer_ops


@dataclass(frozen=True)
class Address:
    channel: str
    chat: str
    thread: str
    author: str

    def __post_init__(self):
        if not all(type(k) is str and k.strip() and k.isprintable() for k in self.keys()):
            raise ValueError("Нужны канал, беседа, ветка и автор")

    def keys(self):
        return self.channel, self.chat, self.thread, self.author


class Conversation:
    """post(address, message, text) доставляет вопрос и возвращает управление.
    Ответ из обработчика чата поступает в reply. При обрыве вызвать close.
    Объявленные ограничения — до суток на ход (по умолчанию пять минут),
    до 128 символов в ответе, сверка допуска при ожидании раз в секунду.
    """

    def __init__(self, address, permitted, post, *, timeout=300):
        if (type(address) is not Address or not callable(permitted) or not callable(post)
                or type(timeout) not in (int, float) or not 0 < timeout <= 86400):
            raise ValueError("Недопустимый канал уточнения или срок ожидания")
        self._address, self.permitted, self.post = address, permitted, post
        self.timeout = timeout
        self.condition = Condition()
        self.pending = self.response = None
        self.closed = self.started = False

    @property
    def address(self):
        return self._address

    def allowed(self):
        return self.permitted(self.address) is True

    def claim(self):
        with self.condition:
            if self.closed or self.started:
                return False
            self.started = True
            return True

    def close(self):
        with self.condition:
            self.closed = True
            self.response = self.pending = None
            self.condition.notify_all()

    def reply(self, address, reply_to, text):
        """Посторонняя реплика не прерывает заказ. Неверный формат не даёт согласия."""
        with self.condition:
            if (self.pending is None or type(address) is not Address or address != self.address
                    or type(reply_to) is not str or reply_to != self.pending[0]
                    or monotonic() >= self.pending[2] or type(text) is not str or len(text) > 128):
                return False
            if not self.allowed():
                self.close()
                return False
            value = text.strip().casefold()
            if value in ("отмена", "отменить", "нет"):
                self.close()
                return True
            if self.pending[1] == "question":
                if value in ("без изменений", "столько же") and self.pending[3] is not None:
                    self.response = self.pending[3]
                elif re.fullmatch(r"[+-]?[0-9]{1,10}", value) and integer_ops.int32(int(value)):
                    self.response = int(value)
                else:
                    # «Изменилось» исключает прежнее число, но не называет новое.
                    return False
            elif value == "подтверждаю":
                self.response = True
            else:
                return False
            self.pending = None
            self.condition.notify_all()
            return True

    def exchange(self, frame):
        if frame["status"] not in ("question", "confirm_example"):
            return None
        question = frame["status"] == "question"
        unchanged = frame["question"].get("unchanged") if question else None
        if unchanged is not None and not integer_ops.int32(unchanged):
            return None
        if question:
            text = frame["question"]["text"]
            text += (" Ответь «Без изменений», укажи новое целое число или выбери «Отмена»."
                     if unchanged is not None else " Ответь целым числом или выбери «Отмена».")
        else:
            name, args, value = frame["example"]
            example = f"{name}({', '.join(map(str, args))}) = {value}"
            text = (f"Добавить открытый пример {example} и проверить обе копии? "
                    f"Дополнительных проб — {frame['extra_trials']}. Ответь «Подтверждаю» или «Отмена».")
        ticket = uuid.uuid4().hex
        deadline = monotonic() + self.timeout
        with self.condition:
            if self.pending is not None or self.closed or not self.allowed():
                return None
            self.pending = ticket, frame["status"], deadline, unchanged
            self.response = None
        try:
            self.post(self.address, ticket, text)
            with self.condition:
                while self.pending is not None:
                    left = deadline - monotonic()
                    if left <= 0 or not self.allowed():
                        self.close()
                        return None
                    # Отзыв допуска может прийти и без сообщения в беседу.
                    self.condition.wait(min(left, 1))
                if self.closed or not self.allowed():
                    return None
                if question:
                    return dict(request=frame["request"], answer=self.response)
                return dict(request=frame["request"], confirm=frame["plan"])
        finally:
            with self.condition:
                self.pending = self.response = None


def terminal_io():
    """Вход только из активного терминала текущего пользователя Linux."""
    import os
    import select
    import sys
    import termios

    fd = sys.stdin.fileno()
    out = sys.stderr.fileno()
    if not os.isatty(fd) or not os.isatty(out):
        raise ValueError("Для беседы нужен терминал")
    uid = os.geteuid()
    device = os.ttyname(fd)
    address = Address("tty", device, str(os.getsid(0)), str(uid))

    def permitted(route):
        try:
            return (route == address and os.geteuid() == uid == os.fstat(fd).st_uid
                    and os.ttyname(fd) == device == os.ttyname(out)
                    and os.tcgetpgrp(fd) == os.getpgrp() and str(os.getsid(0)) == address.thread)
        except OSError:
            return False

    def read(text, timeout):
        if not permitted(address):
            return None
        # Вставленная вместе с числом следующая строка не подтверждает план.
        termios.tcflush(fd, termios.TCIFLUSH)
        print("Александр —", text, file=sys.stderr, flush=True)
        try:
            if select.select([fd], [], [], timeout)[0]:
                data = os.read(fd, 4097)
                if data.endswith(b"\n") and permitted(address):
                    return data[:-1].decode("utf-8")
        except (KeyboardInterrupt, UnicodeError):
            pass
        return None

    return address, permitted, read


def terminal():
    address, permitted, read = terminal_io()

    def post(route, ticket, text):
        answer = read(text, chat.timeout)
        if answer is None or not chat.reply(route, ticket, answer):
            chat.close()

    chat = Conversation(address, permitted, post)
    return chat
