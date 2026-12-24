"""Опыт в отдельной временной папке. Рабочие словари не перезаписываются."""
from collections import defaultdict
from contextlib import redirect_stderr
from hashlib import sha256
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import zlib
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / 'docs/slovar'))
from lemma_build import WORD, PREF, pack, red
from dialogue_pairs import tables


def study():
    import pymorphy3
    lex = defaultdict(set)
    for word, tag, normal, para, _ in pymorphy3.MorphAnalyzer().dictionary.iter_known_words():
        w = word.replace('ё', 'е')
        nf = normal.replace('ё', 'е')
        if WORD.fullmatch(w) and WORD.fullmatch(nf):
            lex[(para, nf)].add((w, red(tag)))

    verbs = HERE / 'verbs.txt'
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / 'trial.txt'

        def build():
            # Эталон полного словаря хранится отдельно от опыта.
            with redirect_stderr(io.StringIO()):
                pack(lex, {}, path, Path(temp) / 'empty', PREF)
            return path.read_bytes()

        before = build()
        full = ROOT / 'app/src/main/assets/lemma_forms.txt'
        if sha256(before).hexdigest() != '3e075f8e33411aa4d90b46b7c0e79087d6ebc938caad611a95f1f62d69228092':
            raise SystemExit('Исходная сборка отличается от контрольной OpenCorpora. Сравнение остановлено.')
        base = Path(temp) / 'base.txt'
        base.write_bytes(before)
        jar = ROOT / 'build/judge-stand.jar'
        old_pairs = Path(temp) / 'pairs.txt'
        pair_file = full.with_name('verb_person_stems.txt')
        initial, current = tables(pair_file.read_bytes())
        old_pairs.write_bytes(initial)
        print('Прибавка к таблице пересказа, байт', len(current) - len(initial), flush=True)
        if current != pair_file.read_bytes():
            raise SystemExit('Обновите таблицу пересказа.')
        with ZipFile(jar) as archive:
            if archive.read('lemma_forms.txt') != full.read_bytes() or archive.read(pair_file.name) != current:
                raise SystemExit('Пересоберите стенд с текущим словарём приложения.')
        # Сохраняем воспроизводимость первоначального опыта с 12 словами.
        for row in verbs.read_text(encoding='utf-8').splitlines():
            lemma, first, second = row.split()
            lex[('trial', lemma)] = {(lemma, 'INFN'), (first, '1per,VERB,pres,sing'), (second, '2per,VERB,pres,sing')}
        trial = build()
        for title, after, source, target, pairs in [
            ('Первый опыт', trial, verbs, path, old_pairs),
            ('Словарь приложения', full.read_bytes(), ROOT / 'docs/slovar/dialogue_verbs.txt', full, pair_file),
        ]:
            print(title, flush=True)
            print('LEM1, байт', len(before), len(after), 'прирост', len(after) - len(before), flush=True)
            print('Разница после zlib, байт', len(zlib.compress(after)) - len(zlib.compress(before)), flush=True)
            subprocess.run(['java', '-jar', str(jar), '--words', str(source), str(base), str(target),
                            str(old_pairs), str(pairs)], check=True)


if __name__ == '__main__':
    study()
