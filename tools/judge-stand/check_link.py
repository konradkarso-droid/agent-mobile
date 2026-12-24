"""Проверка канала с синтетическими данными. Файлы модели и устройства не нужны."""
from pathlib import Path
import math
import subprocess
import sys
import tempfile
import zipfile

from court_link import compare

JAR = Path(sys.argv[1]).resolve()
MODEL = 'c5918166cf0411c654822cfa68555f1c9e08161d8db972d9008e33fe2868fd81'
FIRST = 'Я работаю по субботам.'
SECOND = 'Я не работаю по субботам.'


class Example:
    def __init__(self, answers):
        self.answers = answers
        self.n = 0
        self.reset_count = 0

    def reset(self):
        self.reset_count += 1

    def create_chat_completion(self, *, messages, temperature, max_tokens, stream):
        assert self.reset_count == self.n + 1 and not stream and temperature == 0.0 and max_tokens == 2
        a, b = (FIRST, SECOND) if self.n == 0 else (SECOND, FIRST)
        assert [x['role'] for x in messages] == ['system', 'user']
        assert 'Ответь одной цифрой' in messages[0]['content']
        assert messages[1]['content'] == f'Запись А: {a}\nЗапись Б: {b}\nОтвет:'
        text = self.answers[self.n]
        self.n += 1
        return dict(choices=[dict(message=dict(content=text), finish_reason='stop')])


def trial(model, layer=None, active=lambda: None):
    return compare(model, MODEL, FIRST, SECOND, '2026-05', active=active, read_layer=layer, jar=JAR)


def replay(data, success=True):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / 'пара.m04'
        path.write_bytes(data)
        proc = subprocess.run(['java', '-Dfile.encoding=UTF-8', '-jar', str(JAR), '--compare', str(path)],
                              capture_output=True, timeout=30)
        assert proc.returncode == (0 if success else 2) and FIRST.encode() not in proc.stderr
        return proc.stdout.decode()


def check():
    report, data = trial(Example([' 4', '1']))
    assert '4 / 1' in report and 'За какой период' in report and report == replay(data)
    lines = data.splitlines(keepends=True)
    for broken in (data.replace(FIRST.encode(), SECOND.encode()), data[:-1], data + b'X',
                   b''.join(lines[:3] + lines[3:][::-1])):
        replay(broken, False)
    report, _ = trial(Example(['1.', '4']))
    assert 'ответ не прочитан' in report and 'За какой' not in report
    report, _ = trial(None)
    assert 'не завершила' in report and 'Спектрометр' in report and 'Обычный суд' not in report

    # Показания по обе стороны обученной оси нужны только для проверки маршрута.
    with zipfile.ZipFile(JAR) as z:
        raw = z.read('judge/pryamoy_sud.txt').decode()
    values = {row.split()[0]: list(map(float, row.split()[1:])) for row in raw.splitlines()
              if row.startswith(('mu ', 'sd ', 'w_spor '))}

    def state(scale):
        return [v + scale * s * w for v, s, w in zip(values['mu'], values['sd'], values['w_spor'])]

    yes, no = state(100), state(-100)
    frames = iter([yes, yes, no, no, no, no])

    def layer(wall, head, tail, index):
        assert index == 21 and wall == '<|im_start|>system\n<|im_end|>\n'
        assert head.endswith('Запись Б:') and tail.startswith(' ')
        return next(frames)

    report, data = trial(Example(['1', '1']), layer)
    assert 'Расхождение' in report and 'другие веса' in report and report == replay(data)
    report, _ = trial(Example(['4', '4']), lambda *_: [math.nan] * 3072)
    assert 'выключен' in report and '4 / 4' in report
    model = Example(['4'])
    report, data = trial(model)
    assert 'не завершила' in report and report == replay(data) and 'За какой' not in report

    def halt(*_):
        raise RuntimeError('Остановлено')

    model = Example(['4'])
    report, _ = trial(model, halt)
    assert model.n == 0 and 'Остановка при чтении слоя' in report

    def active():
        if model.n:
            raise InterruptedError()

    try:
        trial(model, active=active)
    except InterruptedError:
        assert model.n == 1
    else:
        raise AssertionError('Отмена не сработала')
    print('M04. Подача, два порядка, обмен с моделью, повтор и остановка проверены на имитации.')


if __name__ == '__main__':
    check()
