"""Сборка английского LEM1 из проверенного архива AGID без сети и внешних пакетов."""
import collections
import hashlib
from pathlib import Path
import re
import runpy
import sys
import zipfile

pack = runpy.run_path(str(Path(__file__).with_name('lemma_build.py')))['pack']
SHA = '561266f842d6aa09da09fbf68e919ee9e1d32bbdcd435e6a0df51546d35a4e91'
POS = {'N': 'NOUN', 'V': 'VERB', 'A': 'ADJF'}


def main(archive, out_dict, out_truth):
    if hashlib.sha256(Path(archive).read_bytes()).hexdigest() != SHA:
        raise ValueError('Ожидался AGID 2016.01.19')
    lex = collections.defaultdict(set)
    truth = collections.defaultdict(set)
    with zipfile.ZipFile(archive) as source:
        name, = [f for f in source.namelist() if f.endswith('/infl.txt')]
        lines = source.read(name).decode('latin1').splitlines()
    for line in lines:
        # Только уверенные разборы и формы без пометок сомнения, уровни 0 и 1.
        entry = re.fullmatch(r'([A-Za-z]{2,48}) ([NVA]): (.+)', line)
        if not entry:
            continue
        base, pos, variants = entry.groups()
        lemma = base.lower()
        tag = POS[pos]
        forms = {lemma}
        for item in re.split(r'[,|]', variants):
            form = re.fullmatch(r'([A-Za-z]{2,48})(?: [01])?(?: [{][^}]*[}])?', item.strip())
            if form:
                forms.add(form[1].lower())
        for word in sorted(forms):
            lex[(tag, lemma)].add((word, tag))
            truth[word].add(lemma + '|' + tag)
    pack(lex, truth, out_dict, out_truth)


if __name__ == '__main__':
    main(*sys.argv[1:])
