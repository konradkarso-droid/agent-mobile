"""Одна учебная пара в разрешённом сеансе уже загруженной llama_cpp.Llama."""
import base64
from pathlib import Path
import re
import struct
import subprocess


def _answer(model, args):
    if model is None:
        return b'stop'
    model.reset()
    response = model.create_chat_completion(
        messages=[dict(role='system', content=args[0]), dict(role='user', content=args[1])],
        temperature=0.0, max_tokens=2, stream=False)
    choice = response['choices'][0]
    if choice['finish_reason'] not in ('stop', 'length'):
        return b'stop'
    text = choice['message']['content']
    if not isinstance(text, str):
        return b'stop'
    return text.strip().encode() if re.fullmatch('[1234]', text.strip()) else b'?'


def compare(model, model_sha, first, second, month, *, active, read_layer=None, jar=None):
    """Вернуть отчёт и снимок в памяти. Запуском, изоляцией, сторожем и
    отменой владеет хозяин движка. active() прерывает работу исключением.
    read_layer(wall, head, tail, layer) возвращает среднее по tail либо None.
    Нельзя передавать в функцию общую модель во время другой генерации.
    """
    if not re.fullmatch(r'[0-9a-f]{64}', model_sha) or not re.fullmatch(r'[0-9]{4}-(0[1-9]|1[0-2])', month):
        raise ValueError('Нужны отпечаток весов и первый месяц.')
    if any(not s.strip() or len(s.encode('utf-16-le')) > 3000 or '\n' in s or '\r' in s for s in (first, second)):
        raise ValueError('Нужны две отдельные записи до 1500 знаков.')
    mode = 'text' if read_layer is None or model is None else 'layer'
    log = bytearray(f'M04/1 {model_sha} {mode} {month}\n{first}\n{second}\n'.encode())
    jar = jar or Path(__file__).with_name('judge-stand.jar')
    active()
    with subprocess.Popen(['java', '-jar', str(jar), '--session'], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as child:
        try:
            child.stdin.write(log)
            child.stdin.flush()
            answers = layers = 0
            for _ in range(9):
                line = child.stdout.readline(65536)
                if not line.endswith(b'\n'):
                    raise RuntimeError('Стенд не завершил обмен.')
                cols = line.rstrip(b'\r\n').split(b'\t')
                if cols[0] == b'done' and len(cols) == 2:
                    if child.wait(timeout=10) != 0:
                        raise RuntimeError('Стенд прервал работу.')
                    return base64.b64decode(cols[1], validate=True).decode(), bytes(log)
                key, kind, *data = cols
                args = [base64.b64decode(x, validate=True).decode() for x in data]
                active()
                if kind == b'text' and len(args) == 2 and answers < 2:
                    answers += 1
                    try:
                        value = _answer(model, args)
                    except (RuntimeError, ValueError, KeyError, TypeError, IndexError):
                        value = b'stop'
                elif kind == b'layer' and len(args) == 4 and read_layer is not None and layers < 6 and not answers:
                    layers += 1
                    try:
                        mean = read_layer(*args[:3], int(args[3]))
                        value = b'?' if mean is None else base64.b64encode(struct.pack('<3072f', *mean))
                    except (RuntimeError, ValueError, TypeError, OverflowError, struct.error):
                        value = b'stop'
                else:
                    raise RuntimeError('Неверный запрос стенда.')
                active()
                row = key + b'\t' + value + b'\n'
                log.extend(row)
                child.stdin.write(row)
                child.stdin.flush()
            raise RuntimeError('Лишний запрос стенда.')
        finally:
            if child.poll() is None:
                child.kill()
