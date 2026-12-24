# Сборка словаря начальных форм для приложения из OpenCorpora (через pymorphy3).
# python3 -I lemma_build.py ВЫХОД_СЛОВАРЯ ВЫХОД_ЭТАЛОНА
#   ВЫХОД_СЛОВАРЯ — app/src/main/assets/lemma_forms.txt (формат — в LemmaDictionary.kt)
#   ВЫХОД_ЭТАЛОНА — все формы словаря с разборами, для сверки чтения на Котлине
import sys, re, collections, time
from pathlib import Path

KEEP = {'NOUN', 'ADJF', 'ADJS', 'COMP', 'VERB', 'INFN', 'PRTF', 'PRTS', 'GRND', 'NUMR', 'ADVB', 'NPRO', 'PRED',
        'PREP', 'CONJ', 'PRCL', 'INTJ', '1per', '2per', '3per', 'sing', 'plur', 'Name', 'Surn', 'Patr', 'Geox',
        'impr', 'past', 'pres', 'futr', 'incl', 'Apro', 'Prnt', 'Ques'}
# Только у имён (пометка Name) — падеж и род: по ним строятся формы имени
# собеседника (LemmaDictionary.nameForms). У остальных слов падежа нет: он
# умножил бы образцы, а потребителям не нужен.
NAME_KEEP = {'nomn', 'gent', 'datv', 'accs', 'ablt', 'loct', 'masc', 'femn', 'ms-f'}
PREF = ['наи', 'по']
WORD = re.compile('[а-я-]+')


def red(tag):
    gs = set(str(tag).replace(' ', ',').split(','))
    keep = KEEP | NAME_KEEP if 'Name' in gs else KEEP
    return ','.join(sorted(g for g in gs if g in keep))


def lcp(a, b):
    k = 0
    while k < min(len(a), len(b)) and a[k] == b[k]:
        k += 1
    return k


# Каждый столбец задан вручную. Не восстанавливаем из основы повелительные
# формы и второе лицо множественного числа, которое может с ними совпадать.
DIALOGUE_TAGS = (
    'INFN', '1per,VERB,pres,sing', '2per,VERB,pres,sing', '3per,VERB,pres,sing',
    '1per,VERB,plur,pres', '3per,VERB,plur,pres',
    'VERB,past,sing', 'VERB,past,sing', 'VERB,past,sing', 'VERB,past,plur',
)


def add_dialogue(lex, truth):
    path = Path(__file__).with_name('dialogue_verbs.txt')
    for no, row in enumerate(path.read_text(encoding='utf-8').splitlines(), 1):
        words = row.replace('ё', 'е').split()
        if len(words) != len(DIALOGUE_TAGS):
            raise ValueError(f'{path.name}:{no} — нужно {len(DIALOGUE_TAGS)} форм')
        nf = words[0]
        for w, t in zip(words, DIALOGUE_TAGS):
            if not re.fullmatch('[а-я]+', w) or w in truth:
                raise ValueError(f'{path.name}:{no} — неверная или уже известная форма {w}')
            lex[('dialogue', nf)].add((w, t))
            truth[w].add(nf + '|' + t)


def main(out_dict, out_truth):
    import pymorphy3
    D = pymorphy3.MorphAnalyzer().dictionary
    t0 = time.time()
    lex = collections.defaultdict(set)      # (paradigm, normal) -> {(form, tag)}
    truth = collections.defaultdict(set)    # form -> {lemma|tag}
    for word, tag, normal, para, idx in D.iter_known_words():
        w = word.replace('ё', 'е')
        nf = normal.replace('ё', 'е')
        if not WORD.fullmatch(w) or not WORD.fullmatch(nf):
            continue
        t = red(tag)
        lex[(para, nf)].add((w, t))
        truth[w].add(nf + '|' + t)
    print('форм', len(truth), 'лексем', len(lex), round(time.time() - t0), 'с', file=sys.stderr)

    add_dialogue(lex, truth)
    pack(lex, truth, out_dict, out_truth, PREF)


def pack(lex, truth, out_dict, out_truth, prefixes=()):
    """Общая упаковка LEM1. Приставки сравнительной степени нужны только русскому."""
    pat = collections.Counter()
    extra = {}
    rows = []
    for (para, nf), forms in lex.items():
        split = []
        for w, t in sorted(forms):
            pre = ''
            for p in prefixes:
                if w.startswith(p) and not nf.startswith(p) and lcp(w[len(p):], nf) > lcp(w, nf):
                    pre, w = p, w[len(p):]
                    break
            split.append((pre, w, t))
        stem = split[0][1]
        for _, w, _ in split[1:]:
            stem = stem[:lcp(stem, w)]
        # Начальная форма — основа плюс своё окончание; если она с основой не
        # сходится, основа укорачивается до общего с ней начала.
        stem = stem[:lcp(stem, nf)]
        entries = tuple(sorted(set((pre, w[len(stem):], t) for pre, w, t in split)))
        key = (nf[len(stem):], entries)
        if para == 'dialogue':
            extra[key] = None
        else:
            pat[key] += 1
        rows.append((stem, key))

    ends = collections.Counter(e for _, es in pat for e in es)
    tags = [t for t, _ in collections.Counter(e[2] for e in ends.elements()).most_common()]
    # Дополнение использует прежние теги. Новые образцы и окончания идут
    # в хвосте, чтобы не перенумеровывать весь словарь при каждой правке.
    for key in extra:
        pat.setdefault(key, 0)
        for e in key[1]:
            ends.setdefault(e, 0)
    tid = {t: i for i, t in enumerate(tags)}
    eorder = [e for e, _ in ends.most_common()]
    eid = {e: i for i, e in enumerate(eorder)}
    porder = [p for p, _ in pat.most_common()]
    pid = {p: i for i, p in enumerate(porder)}

    lines = ['LEM1', f'T {len(tags)}']
    lines += tags
    lines.append(f'E {len(eorder)}')
    lines += [f'{pre}|{suf}|{tid[t]}' for pre, suf, t in eorder]
    lines.append(f'P {len(porder)}')
    lines += [f'{ls}|' + ' '.join(str(eid[e]) for e in es) for ls, es in porder]
    rows.sort(key=lambda r: (r[0], pid[r[1]]))
    lines.append(f'S {len(rows)}')
    prev = ''
    for st, p in rows:
        k = lcp(st, prev)
        lines.append(f'{k}{st[k:]} {pid[p]}')
        prev = st
    data = ('\n'.join(lines) + '\n').encode('utf-8')
    open(out_dict, 'wb').write(data)
    print('словарь', len(data), 'байт; тегов', len(tags), 'окончаний', len(eorder), 'образцов', len(porder),
          'основ', len(rows), file=sys.stderr)

    with open(out_truth, 'w', encoding='utf-8') as f:
        for w in sorted(truth):
            f.write(w + '\t' + ';'.join(sorted(truth[w])) + '\n')
    print('эталон', len(truth), 'форм', file=sys.stderr)


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
