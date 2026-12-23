#!/usr/bin/env python3
"""Проверка «мозг собирается без Android».

Зачем. Перенос мозга на компьютер держится на том, что файлы слоёв L1 и L3
собираются обычной Java, без Android. Архитектурный прибор (tools/audit)
смотрит только на прямые импорты Android: файл, который зовёт функцию из
соседнего файла, привязанного к телефону, он не видит. Эта проверка собирает
файлы по-настоящему. Затем запускает PlanProbe.kt с диалогом, отменой
и локальным поручением с DOCX.
Обновление списков через --refresh только проверяет компиляцию.

Что делает. Берёт список must-compile.txt, подкладывает пустые заглушки
аннотаций Room (RoomStubs.kt), собирает DocumentText через javac и Kotlin через kotlinc.
Красная в следующих случаях.
  - файл из списка не собирается (сообщение называет файл и причину);
  - новый файл мозга из карты слоёв (.github/workflows/audit.yml), не записанный
    ни в must-compile.txt, ни в debt.txt, не собирается: он собирается вместе со
    списком, и если собирается, это только заметка (список пополнит --refresh);
  - файл есть в обоих списках или исчез с диска;
  - компилятор упал, не назвав ни одного файла (код выхода 2): молчание
    проверки не должно выглядеть как «всё собирается».
  - PlanProbe не прошёл при работе с уже собранными классами.

debt.txt — файлы мозга, которые пока не собираются, с первой причиной.
Это долг переноса; список должен только сокращаться.

Границы. Два сценария не покрывают остальные тесты приложения и не доказывают
совпадение поведения с телефоном. Не видит библиотеки, которых нет в
--libs: файл, зависящий от них, попадает в долг, пока их не подложат. Нужен
Kotlin той же версии, что у приложения, и полный JDK (в CI используется JDK 21). На другой версии
результат может отличаться. Заглушки Room пусты: что Room сгенерирует по
аннотациям, здесь не проверяется. Не замечает файл в debt.txt, который уже
собирается: такие файлы убирает --refresh.

Обновить списки после правки (например, когда файл перестал зависеть от
телефона):
    python3 tools/brain-jvm/check.py --refresh --libs путь/к/json.jar
Обновление собирает файлы по кругу, убирая те, что не собираются, пока остаток
не соберётся целиком; это несколько прогонов компилятора. Если среде жалко
времени на один вызов, добавь --budget СЕКУНДЫ: при исчерпании скрипт
сохраняет состояние в --work и выходит с кодом 75, повторный запуск той же
команды продолжает с места остановки.

Коды выхода: 0 всё собирается; 1 красная проверка; 2 сломан сам инструмент;
64 неверные аргументы; 75 обновление не закончено (см. --budget).
"""
import argparse
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import time

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parent.parent
SRC = REPO / 'app/src/main/java/com/uroboros'
MAP_FILE = REPO / '.github/workflows/audit.yml'
MUST = HERE / 'must-compile.txt'
DEBT = HERE / 'debt.txt'
STUBS = HERE / 'RoomStubs.kt'
BRAIN_LAYERS = ('L1', 'L3')
# Чистые модели из соседних модулей: приложение берёт их оттуда, и мозг на них опирается.
EXTRA_MODEL_DIRS = ('gguf_lib/src/main/java', 'whisper_lib/src/main/java')

# Аннотации Room не считаются привязкой к Android: для них есть заглушки.
ANDROID_IMPORT = re.compile(
    r'^import (android|androidx)\.(?!room\.(Entity|Index|Dao|Insert|Update|Delete|Query'
    r'|Transaction|PrimaryKey|ColumnInfo|OnConflictStrategy)\b)', re.M)
COMPILER_ERROR = re.compile(r'^(.*?\.kt):(\d+):(\d+): error: (.*)$')


def die(code, text):
    print(text, file=sys.stderr)
    sys.exit(code)


def layers():
    text = MAP_FILE.read_text(encoding='utf-8')
    return dict(re.findall(r'"([^"]+\.kt)":"(L\d)"', text))


def read_list(path):
    items = {}
    if not path.exists():
        return items
    for line in path.read_text(encoding='utf-8').splitlines():
        if not line.strip() or line.startswith('#'):
            continue
        name, _, reason = line.partition('  # ')
        items[name.strip()] = reason.strip()
    return items


def write_list(path, header, items):
    lines = [f'# {h}' for h in header]
    for name in sorted(items):
        reason = items[name]
        lines.append(f'{name}  # {reason}' if reason else name)
    path.write_text('\n'.join(lines) + '\n', encoding='utf-8')


def extra_files():
    found = []
    for d in EXTRA_MODEL_DIRS:
        for p in sorted((REPO / d).rglob('*.kt')):
            if '/models/' in str(p) and not re.search(r'^import androidx?\.', p.read_text(encoding='utf-8'), re.M):
                found.append(str(p))
    return found


def toolchain(libs):
    kotlinc = shutil.which('kotlinc')
    if not kotlinc:
        die(2, 'kotlinc не найден в PATH: проверка не может собрать ни один файл.')
    coroutines = pathlib.Path(kotlinc).resolve().parent.parent / 'lib' / 'kotlinx-coroutines-core-jvm.jar'
    if not coroutines.exists():
        die(2, f'в поставке kotlinc нет {coroutines.name}: проверка не может собрать ни один файл.')
    classpath = [str(coroutines)] + [x for x in libs.split(':') if x]
    for jar in classpath:
        if not pathlib.Path(jar).exists():
            die(2, f'библиотека не найдена: {jar}')
    return kotlinc, ':'.join(classpath)


def compile_files(tool, files, *, probe=False):
    """Собирает классы в одном временном каталоге и при обычной проверке запускает диалог."""
    kotlinc, classpath = tool
    out = tempfile.mkdtemp(prefix='brain-jvm-')
    try:
        # Обмен TXT/DOCX в ChatTasks использует тот же Java-класс, что и приложение.
        try:
            java = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', out, str(SRC / 'documents/DocumentText.java')],
                                  capture_output=True, text=True)
        except OSError as exc:
            die(2, f'Для сборки DocumentText нужен JDK с javac: {exc}')
        if java.returncode:
            die(2, 'Не удалось собрать DocumentText.java на JVM.\n' + java.stderr[-2000:])
        classpath = f'{out}:{classpath}'
        cmd = [kotlinc, '-J-Xmx3g', '-nowarn', '-cp', classpath, '-d', out] + files + extra_files() + [str(STUBS)]
        if probe:
            cmd.append(str(HERE / 'PlanProbe.kt'))
        run = subprocess.run(cmd, capture_output=True, text=True)
        if probe and run.returncode == 0:
            runtime = pathlib.Path(kotlinc).resolve().parent.parent / 'lib' / 'kotlin-stdlib.jar'
            try:
                result = subprocess.run(['java', '-cp', f'{classpath}:{runtime}',
                                         'com.uroboros.will.tasks.PlanProbeKt'], timeout=30)
            except (OSError, subprocess.TimeoutExpired) as exc:
                die(2, f'Не удалось запустить проверку диалога на JVM: {exc}')
            if result.returncode:
                die(1, 'Код собрался, но проверка плана из чата на JVM не прошла.')
    finally:
        shutil.rmtree(out, ignore_errors=True)
    errors = {}
    for line in run.stderr.splitlines():
        m = COMPILER_ERROR.match(line)
        if m:
            message = m.group(4)
            message = message.rstrip()
            if message.endswith(':'):  # многострочное сообщение: подробности в выводе компилятора
                message += ' см. вывод компилятора'
            errors.setdefault(m.group(1), []).append((int(m.group(2)), message))
    return run.returncode, errors, run.stderr


def relative(path):
    try:
        return str(pathlib.Path(path).resolve().relative_to(SRC))
    except ValueError:
        return path


def check(libs):
    lay = layers()
    must, debt = read_list(MUST), read_list(DEBT)
    problems = []
    for name in sorted(set(must) & set(debt)):
        problems.append(f'{name}: записан и в must-compile.txt, и в debt.txt')
    for title, items in (('must-compile.txt', must), ('debt.txt', debt)):
        for name in sorted(items):
            if not (SRC / name).exists():
                problems.append(f'{name}: есть в {title}, но файла нет — убери из списка')
    brain = sorted(n for n, l in lay.items() if l in BRAIN_LAYERS and (SRC / n).exists())
    new = [n for n in brain if n not in must and n not in debt]

    tool = toolchain(libs)
    present = [str(SRC / n) for n in sorted(must) if (SRC / n).exists()]
    code, errors, stderr = compile_files(tool, present + [str(SRC / n) for n in new], probe=True)
    if code != 0 and not errors:
        die(2, 'Компилятор завершился с ошибкой, не назвав ни одного файла. Хвост его вывода:\n' + stderr[-2000:])
    # Одна причина обычно валит много файлов сразу: показываем её один раз со счётом.
    groups = {}
    for path, found in errors.items():
        line, message = found[0]
        if relative(path) in new:
            problems.append(f'{relative(path)}:{line}: новый файл мозга не собирается без Android — {message} '
                            f'(если это временно, впиши его в debt.txt командой --refresh)')
        else:
            groups.setdefault(message, []).append(f'{relative(path)}:{line}')
    for message, where in sorted(groups.items(), key=lambda kv: (-len(kv[1]), kv[0])):
        where.sort()
        if len(where) == 1:
            problems.append(f'{where[0]}: не собирается без Android — {message}')
        else:
            problems.append(f'{message} — в {len(where)} файлах, например: {", ".join(where[:3])}')

    failed = {relative(path) for path in errors}
    new_ok = [n for n in new if n not in failed]
    builds = sum(1 for n in brain if n in must) + len(new_ok)
    print(f'Мозг (L1/L3) без Android: всего {len(brain)} · собирается {builds} · в долге {sum(1 for n in brain if n in debt)}')
    if new_ok:
        print(f'ℹ️ Новых файлов мозга, которые собираются, но не записаны в must-compile.txt: {len(new_ok)} '
              f'({", ".join(new_ok[:5])}). Запиши командой --refresh, чтобы их поломку заметила проверка.')
    if problems:
        print(f'\n❌ Проблем: {len(problems)}')
        for p in problems:
            print(f'  - {p}')
        return 1
    print('✅ Все файлы из must-compile.txt собираются.')
    return 0


def refresh(libs, work, budget):
    lay = layers()
    work.mkdir(parents=True, exist_ok=True)
    state_file = work / 'state.json'
    started = time.time()
    if state_file.exists():
        state = json.loads(state_file.read_text(encoding='utf-8'))
    else:
        candidates, reasons = [], {}
        for path in sorted(SRC.rglob('*.kt')):
            name = str(path.relative_to(SRC))
            hit = ANDROID_IMPORT.search(path.read_text(encoding='utf-8'))
            if hit:
                reasons[name] = 'прямой импорт Android: ' + hit.group(0)[7:].strip()
            else:
                candidates.append(name)
        state = {'candidates': candidates, 'reasons': reasons, 'round': 0}
    tool = toolchain(libs)
    while True:
        if budget and time.time() - started > budget:
            state_file.write_text(json.dumps(state, ensure_ascii=False), encoding='utf-8')
            print(f'Время вышло на круге {state["round"]}, осталось файлов: {len(state["candidates"])}. '
                  f'Запусти ту же команду ещё раз.')
            return 75
        state['round'] += 1
        code, errors, stderr = compile_files(tool, [str(SRC / n) for n in state['candidates']])
        if code != 0 and not errors:
            die(2, 'Компилятор завершился с ошибкой, не назвав ни одного файла. Хвост вывода:\n' + stderr[-2000:])
        failed = {relative(p): found for p, found in errors.items() if relative(p) in state['candidates']}
        print(f'круг {state["round"]}: файлов {len(state["candidates"])}, с ошибками {len(failed)}', flush=True)
        if not failed:
            break
        for name, found in failed.items():
            state['reasons'][name] = found[0][1]
            state['candidates'].remove(name)
        state_file.write_text(json.dumps(state, ensure_ascii=False), encoding='utf-8')

    keep = set(state['candidates'])
    write_list(MUST, ['Файлы, которые собираются обычной Java без Android (проверка check.py).',
                      'Список строится командой --refresh; руками править только удаление.'],
               {n: '' for n in keep})
    debt = {n: state['reasons'].get(n, 'не собрался') for n, l in lay.items()
            if l in BRAIN_LAYERS and n not in keep and (SRC / n).exists()}
    write_list(DEBT, ['Файлы мозга (L1/L3), которые пока не собираются без Android, и первая причина.',
                      'Список строится командой --refresh и должен только сокращаться.'], debt)
    state_file.unlink(missing_ok=True)
    brain = [n for n, l in lay.items() if l in BRAIN_LAYERS and (SRC / n).exists()]
    print(f'Готово: мозга {len(brain)}, собирается {sum(1 for n in brain if n in keep)}, в долге {len(debt)}.')
    return 0


def main():
    ap = argparse.ArgumentParser(description='Проверка «мозг собирается без Android» (подробности — в начале файла).')
    ap.add_argument('--libs', default=os.environ.get('BRAIN_JVM_LIBS', ''),
                    help='jar-файлы через двоеточие, кроме корутин (там, где org.json)')
    ap.add_argument('--refresh', action='store_true', help='пересобрать must-compile.txt и debt.txt')
    ap.add_argument('--budget', type=int, default=0, help='секунд на один запуск --refresh; 0 — без предела')
    ap.add_argument('--work', default=str(pathlib.Path(tempfile.gettempdir()) / 'brain-jvm-refresh'),
                    help='где --refresh хранит состояние между запусками')
    args = ap.parse_args()
    if args.refresh:
        sys.exit(refresh(args.libs, pathlib.Path(args.work), args.budget))
    sys.exit(check(args.libs))


if __name__ == '__main__':
    main()
