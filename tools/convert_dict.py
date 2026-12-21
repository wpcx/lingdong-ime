#!/usr/bin/env python3
"""Convert rime-ice dict yaml files to compact offline asset.

Output lines: pinyin_with_apostrophes<TAB>word<TAB>weight
Sorted by pinyin (apostrophes removed for sort key) then weight desc.
Source: rime-ice (GPL-3.0), cn_dicts/base.dict.yaml + cn_dicts/8105.dict.yaml
"""
import base64, glob, gzip, os, sys

SRC = os.path.join(os.path.dirname(__file__), '..', 'dict-src')
OUT = os.path.join(os.path.dirname(__file__), '..', 'app/src/main/assets/dict.txt')

# base.dict.yaml is stored in the repo as split gzip+base64 parts
# (dict-src/base.dict.yaml.gz.b64.part*) because of upload size limits;
# restore it on first use.
_base = os.path.join(SRC, 'base.dict.yaml')
if not os.path.exists(_base):
    _parts = sorted(glob.glob(os.path.join(SRC, 'base.dict.yaml.gz.b64.part*')))
    _b64 = b''.join(open(p, 'rb').read() for p in _parts)
    with open(_base, 'wb') as _f:
        _f.write(gzip.decompress(base64.b64decode(_b64)))
    print('restored base.dict.yaml from', len(_parts), 'parts')

entries = {}  # (pinyin_joined, word) -> [syllables, weight]

def load(fname, min_weight, keep_single):
    path = os.path.join(SRC, fname)
    n = 0
    with open(path, encoding='utf-8') as f:
        in_body = False
        for line in f:
            line = line.rstrip('\n')
            if line == '...':
                in_body = True
                continue
            if not in_body or not line or line.startswith('#'):
                continue
            parts = line.split('\t')
            if len(parts) < 3:
                continue
            word, pinyin, weight = parts[0], parts[1], parts[2]
            if not weight.isdigit():
                continue
            weight = int(weight)
            if weight < min_weight and not (keep_single and len(word) == 1):
                continue
            if len(word) > 10:
                continue
            syllables = pinyin.split(' ')
            if len(syllables) != len(word):
                # skip entries whose syllable count does not match characters
                # (mostly mixed alphanumeric entries we do not want)
                continue
            if not all(s.isalpha() and s.islower() for s in syllables):
                continue
            key = (''.join(syllables), word)
            old = entries.get(key)
            if old is None or weight > old[1]:
                entries[key] = (syllables, weight)
            n += 1
    print(fname, 'kept lines', n)

load('8105.dict.yaml', 1, True)
load('base.dict.yaml', 30, False)

rows = []
for (joined, word), (syllables, weight) in entries.items():
    rows.append((joined, "'".join(syllables), word, weight))
rows.sort(key=lambda r: (r[0], -r[3]))

os.makedirs(os.path.dirname(OUT), exist_ok=True)
with open(OUT, 'w', encoding='utf-8') as f:
    for joined, syl, word, weight in rows:
        f.write(f"{syl}\t{word}\t{weight}\n")
print('total entries', len(rows), 'bytes', os.path.getsize(OUT))
