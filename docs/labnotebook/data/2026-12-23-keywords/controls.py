"""Recreate the five indexed literal controls. Use python3 controls.py WORKDATA OUTPUT."""
import hashlib
import json
import re
import sys
from collections import Counter
from pathlib import Path as P
if len(sys.argv) != 3:
    raise SystemExit('usage: python3 controls.py WORKDATA NEW_OUTPUT_DIRECTORY')
inputs = P(sys.argv[1])
root = P(sys.argv[2])
root.mkdir(parents=True)


def checksum(f):
    return hashlib.sha256(f.read_bytes()).hexdigest()


source = json.loads((inputs / 'index.json').read_text())
assert checksum(inputs / 'index.json') == '7b1ae37d9b417319e1a61d95ebbcce3b31e826283a92f427563b6de0249146dd'
specs = {}


def prepare(name, src, n, collision=None):
    old = inputs / src
    assert checksum(old / 'corpus.bin') == source[src]['hashes']['corpus.bin']
    text = (old / 'corpus.bin').read_bytes().decode()[:100000]
    freq = Counter(re.findall('[A-Za-z][A-Za-z_]{1,15}', text) if src != 'subtitles-zh' else re.findall('(?=([一-鿿]{2}))', text))
    terms = []
    # Make 24 absent pairs share the bucket for "th" in the specified hash.
    if collision:
        for j in range(24):
            first = 21504 + ord('t')
            second = 21504 + ord('h')
            if collision == 'first':
                first += 32 * j
            else:
                second += 32 * j
            terms.append(chr(first) + chr(second))
    initials = Counter()
    for w in sorted(freq, key=lambda w: (-freq[w], w)):
        c = ord(w[0]) % 128
        if initials[c] < (1 if collision else 4):
            terms.append(w)
            initials[c] += 1
        if len(terms) == n:
            break
    assert len(set(terms)) == n and len(set((ord(w[0]) % 128 for w in terms))) * 4 >= n
    d = root / name
    d.mkdir(exist_ok=True)
    files = {
        'corpus.bin': text,
        'patterns.tsv': ''.join((f'{i}\t{w}\n' for i, w in enumerate(terms, 1))),
        'patterns.hs': ''.join((f'{i}:/{w}/\n' for i, w in enumerate(terms, 1)))}
    for filename, content in files.items():
        (d / filename).write_bytes(content.encode())
    # Convert Python offsets to UTF-16 code units before hashing events.
    units = [0]
    for c in text:
        units.append(units[-1] + 1 + (ord(c) > 65535))
    hits = []
    overlap = False
    for i, w in enumerate(terms, 1):
        at = text.find(w)
        while at >= 0:
            hits.append(f'{i}:{units[at]}:{units[at + len(w)]}\n')
            nxt = text.find(w, at + 1)
            overlap |= 0 <= nxt < at + len(w)
            at = nxt
    spec = dict(
        family='control', source=src, bytes=len(text.encode()),
        utf16=units[-1], patterns=n, hashes={f: checksum(d / f) for f in files}, hits=len(hits),
        self_overlap=overlap, spans=hashlib.sha256(''.join(sorted(hits)).encode()).hexdigest())
    specs[name] = spec
    print(name, n, units[-1], len(hits), spec['spans'][:12])


prepare('prose32', 'sherlock-dense', 32)
prepare('logs64', 'thunderbird-events', 64)
prepare('zh96', 'subtitles-zh', 96)
prepare('aliasold', 'sherlock-dense', 32, 'first')
prepare('aliasnew', 'sherlock-dense', 32, 'second')
(root / 'index.json').write_text(json.dumps(specs, indent=2, sort_keys=True))
