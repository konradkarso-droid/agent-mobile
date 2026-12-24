"""Целостность серий на заданных ответах. Модель не нужна."""
from contextlib import redirect_stderr
from hashlib import sha256
from pathlib import Path
import io
import struct
import subprocess
import sys

from measure import evaluate, questions, take

jar = Path(sys.argv[1]).resolve()
model, frames = questions(jar)
assert model == b'c5918166cf0411c654822cfa68555f1c9e08161d8db972d9008e33fe2868fd81'
assert [t[:1] for t in frames] == [b'L'] * 4 + [b'L', b'L', b'T', b'T'] * 64
assert [t[:1] for t in questions(jar, 'gaps')[1]] == [b'T'] * 16


def answer(task):
    return (3, b'') if task[:1] == b'L' else (7, b'1')


with redirect_stderr(io.StringIO()):
    result = evaluate(jar, model, frames, answer).decode()
    gaps = evaluate(jar, model, questions(jar, 'gaps')[1], answer, 'gaps').decode()

    people = evaluate(jar, model, questions(jar, 'people')[1], answer, 'people').decode()

    ctx = questions(jar, 'context')[1]
    assert len(ctx) == 88 and all(t[:1] == b'T' for t in ctx)
    context = evaluate(jar, model, ctx, answer, 'context').decode()
    empty = evaluate(jar, model, ctx, lambda task: (1, b''), 'context').decode()
    agree = evaluate(jar, model, questions(jar, 'people')[1], lambda task: (7, b'2'), 'people').decode()

assert empty.count('Прочитано 0 из 8') == 2 and 'Прочитано 0 из 28' in empty and 'ложных тревог 0' in empty
assert 'Споров найдено 8 из 8, ложных тревог 20' in context
assert 'на ложных тревогах 18, на настоящих спорах 0' in context
assert 'Вопросов об участнике 0 из 4.' in context
assert 'на ложных тревогах 4, на настоящих спорах 0' in context
assert agree.count('Вопросов об исключительности 4, при 2 / 2 из них 4') == 2
assert 'Один автор    ·    споров 8, разные 8, совпали 0, неясно 0, вопросов 8,' in people
assert 'Ответ Александра    ·    споров 8, разные 0, совпали 8, неясно 0, вопросов 0,' in people
assert 'Один автор    ·    споров 4, разные 4, совпали 0, неясно 0, вопросов 0,' in people
assert 'Без показаний сита 64.' in result
assert 'Все пары | нет | 64 | 64 | 32 | 32 | 0 / 0 / 0 | 0 | 0 | 0 | 896' in result
assert gaps.count('[11, 11, 11, 11]') == 2

try:
    take(io.BytesIO(b'x'), 2)
except ValueError:
    pass
else:
    raise AssertionError('Принят неполный блок.')

data = model + struct.pack('>I', len(frames))
for task in frames:
    ms, value = answer(task)
    data += sha256(task).digest() + struct.pack('>QI', ms, len(value)) + value

for invalid in (b'!' + data[1:], data[:68] + data[112:156] + data[68:112] + data[156:],
                data[:108] + struct.pack('>I', 2**31) + data[112:], data[:-1], data + b'?'):
    proc = subprocess.run(['java', '-jar', str(jar), '--report'], input=invalid, capture_output=True, timeout=30)
    assert proc.returncode != 0 and not proc.stdout

print('Четыре серии и отказ при повреждении данных проверены.')
