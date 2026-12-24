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

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / 'docs/slovar'))
from lemma_build import WORD, PREF, pack, red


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
        if sha256(before).digest() != sha256(full.read_bytes()).digest():
            raise SystemExit('Исходная сборка отличается от словаря приложения. Сравнение остановлено.')
        for row in verbs.read_text(encoding='utf-8').splitlines():
            lemma, first, second = row.split()
            lex[('trial', lemma)] = {(lemma, 'INFN'), (first, '1per,VERB,pres,sing'), (second, '2per,VERB,pres,sing')}
        after = build()
        print('LEM1, байт', len(before), len(after), 'прирост', len(after) - len(before), flush=True)
        print('Разница после zlib, байт', len(zlib.compress(after)) - len(zlib.compress(before)), flush=True)
        subprocess.run(['java', '-jar', str(ROOT / 'build/judge-stand.jar'),
                        '--words', str(verbs), str(path)], check=True)


if __name__ == '__main__':
    study()
