"""Пары для пересказа. Сохраняем номера прежних образцов UVS1."""
from hashlib import sha256
from pathlib import Path
import re
import sys

from lemma_build import lcp

ORIGINAL = 'cbc1487951f14bf1cc1052c9e8412248d1714ff6318c806e22fb6984b05a474e'


def tables(source):
    lines = source.decode('utf-8').splitlines()
    if lines[0] != 'UVS1':
        raise ValueError('Ожидался UVS1')
    start = int(lines[1]) + 2
    endings = [tuple(x.split()) for x in lines[2:start]]
    pairs = set()
    for row in Path(__file__).with_name('dialogue_verbs.txt').read_text(encoding='utf-8').splitlines():
        a, b = row.split()[1:3]
        n = lcp(a, b)
        pairs.add((a[:n], endings.index((a[n:], b[n:]))))
    stem = ''
    rows = set()
    for line in lines[start:]:
        keep, tail, index = re.fullmatch(r'(\d+)(\D*) (\d+)', line).groups()
        stem = stem[:int(keep)] + tail
        rows.add((stem, int(index)))

    def encode(data):
        result = lines[:start]
        previous = ''
        for st, index in sorted(data):
            n = lcp(previous, st)
            result.append(f'{n}{st[n:]} {index}')
            previous = st
        return ('\n'.join(result) + '\n').encode('utf-8')

    base = encode(rows - pairs)
    updated = encode(rows | pairs)
    if sha256(base).hexdigest() != ORIGINAL or source != encode(rows):
        raise ValueError('Исходные пары или образцы UVS1 изменились. Проверьте их перед сборкой.')
    return base, updated


if __name__ == '__main__':
    source = Path(__file__).resolve().parents[2] / 'app/src/main/assets/verb_person_stems.txt'
    Path(sys.argv[1]).write_bytes(tables(source.read_bytes())[1])
