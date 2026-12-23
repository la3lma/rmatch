"""Count probes and candidate visits for Thunderbird, reading the raw CRLF input.
Run with python3 -B counts.py /path/to/workdata.
"""
import hashlib
import json
import sys
from collections import Counter, defaultdict
from pathlib import Path


def add_endpoints(table, short, stride, first_mask, second_mask):
    identifier, word = short
    for column in range(second_mask + 1):
        table[ord(word[-1]) & first_mask, column].append((identifier, word, 3))
    if stride == 5:
        for row in range(first_mask + 1):
            table[row, ord(word[0]) & second_mask].append((identifier, word, -1))


def build_index(terms, stride, first_bits):
    second_bits = 12 - first_bits
    first_mask = (1 << first_bits) - 1
    second_mask = (1 << second_bits) - 1

    def key(left, right):
        return ord(left) & first_mask, ord(right) & second_mask

    table = defaultdict(list)
    short = next(item for item in terms if len(item[1]) == 4)
    assert sum(len(word) == 4 for _, word in terms) == 1
    for identifier, word in terms:
        if len(word) > 4:
            assert len(word) > stride
        for offset in range(min(stride, len(word) - 1)):
            table[key(*word[offset:offset + 2])].append((identifier, word, offset))
    if stride >= 4:
        add_endpoints(table, short, stride, first_mask, second_mask)
    return table, key, short


def count(terms, text, manifest, stride, first_bits):
    table, key, short = build_index(terms, stride, first_bits)
    hits = []
    calls = 0
    visits = Counter()

    def verify(identifier, word, start):
        nonlocal calls
        calls += 1
        if text.startswith(word, start):
            hits.append(f'{identifier}:{start}:{start + len(word)}\n')

    if stride == 5:
        verify(*short, 0)
    probes = (len(text) - 1) // stride
    for i in range(probes):
        index = (i + 1) * stride - 1
        for identifier, word, offset in table.get(key(text[index], text[index + 1]), ()):
            start = index - offset
            visits[i // 256] += 1
            if stride == 3 or text.startswith(word[-1], start + len(word) - 1):
                verify(identifier, word, start)
    if stride >= 4:
        verify(*short, probes * stride + int(stride == 5))
    assert max(visits.values()) < 256, 'simulation requires no dense fallback'
    assert hashlib.sha256(''.join(sorted(hits)).encode()).hexdigest() == manifest['spans']
    print(stride, probes, sum(visits.values()), max(visits.values()), calls, len(hits))


def main(root):
    case = 'thunderbird-events'
    manifest = json.loads((root / 'index.json').read_bytes())[case]
    data = root / case
    text = (data / 'corpus.bin').read_bytes().decode('ascii')
    assert len(text) == manifest['utf16']
    terms = [item.split('\t') for item in (data / 'patterns.tsv').read_text().splitlines()]
    print('stride probes visits peak_per_batch full_checks_including_boundaries hits')
    for args in [(3, 7), (4, 7), (5, 6)]:
        count(terms, text, manifest, *args)


if __name__ == '__main__':
    main(Path(sys.argv[1]))
