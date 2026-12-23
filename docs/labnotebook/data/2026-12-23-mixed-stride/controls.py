"""Rebuild four mixed-stride controls, without any benchmark or library dependency.

Use python3 controls.py WORKDATA OUTPUT. WORKDATA contains the original corpus.bin
files under sherlock-dense, hdfs-events and issue-keywords. Use a separate OUTPUT.
All natural inputs are complete and unmodified. Search case-sensitive substrings,
including occurrences inside longer identifiers. The diagnostic input is synthetic.
"""
from collections import Counter
from hashlib import sha256
import json
from pathlib import Path
import re
import sys

PROSE = "time Holmes little should before matter morning however Sherlock through"
LOGS = ("WARN DataNode PacketResponder FSNamesystem NameSystem DataXceiver "
        "addStoredBlock blockMap updated terminating Received Receiving "
        "FSDataset Deleting current invalidSet")
CODE = ("self string ByteSlice inline needle Examples haystack collect iterator feature "
        "replacement splitter invalid Returns method Option codepoint Unicode lifetime "
        "assert")
INPUTS = {
    "mixed-prose": ("sherlock-dense", PROSE, "242ec73a70f0a03dcbe007e32038e7deeaee004aaec9a09a07fa322743440fa8"),
    "mixed-log": ("hdfs-events", LOGS, "7c967000980c086ed55fa6544ba4f05fe66d44622795e890c68caf8bbb635035"),
    "mixed-code": ("issue-keywords", CODE, "39786e37db71a3ec12138e66f0cb86b3b4a4405f040fd4875d346e3a1fbe2dd6"),
    "mixed-dense": ("synthetic", PROSE, None),
}


def digest(raw):
    return sha256(raw).hexdigest()


def diagnostic():
    # Probe i checks text[5*i+4:5*i+6]. Its second unit is 't' at every
    # probe in batch one. The short match at 1280 belongs to that batch,
    # while later occurrences must survive the fallback to String.indexOf.
    return (b"t" * 1280 + b"time Holmes " + b"t" * 96000 +
            b" " + PROSE.encode("ascii") + b" time")


def projection(text, words):
    # Count candidate probes under the mixed 6+6-bit table. This models
    # table traffic and the first dense batch, independently of the JVM.
    a, z = ord(words[0][0]) & 63, ord(words[0][-1]) & 63
    pairs = Counter((ord(w[i]) & 63, ord(w[i + 1]) & 63)
                    for w in words for i in range(min(5, len(w)-1)))
    units = text.encode("utf-16le")[::2]
    checks = row = column = probes = batch = 0
    fallback = None
    for i in range(4, len(units)-1, 5):
        x, y = units[i] & 63, units[i+1] & 63
        probes += 1
        row += x == z
        column += y == a
        hits = pairs[x, y] + (x == z) + (y == a)
        batch += hits
        checks += hits
        if probes % 256 == 0 or i+6 >= len(units):
            if batch >= 256:
                fallback = probes * 5
                break
            batch = 0
    return dict(probes=probes, row=row, column=column, checks=checks,
                fallback_long_start=fallback)


def prepare(root, out, name, source, literals, expected):
    words = literals.split()
    assert len(set(words)) == len(words) and 10 <= len(words) <= 31
    assert len({w[0] for w in words}) * 4 >= len(words)
    assert all(re.fullmatch("[A-Za-z]+", w) for w in words)
    assert len(words[0]) == 4 and all(6 <= len(w) <= 64 for w in words[1:])
    raw = diagnostic() if expected is None else (root / source / "corpus.bin").read_bytes()
    if expected and digest(raw) != expected:
        raise ValueError("Unexpected source bytes for " + source)
    text = raw.decode("utf-8")
    offsets = [0]
    for ch in text:
        offsets.append(offsets[-1] + 1 + (ord(ch) > 65535))
    assert offsets[-1] >= 65536
    events = []
    counts = {}
    for pos, word in enumerate(words, 1):
        i = text.find(word)
        counts[word] = 0
        while i >= 0:
            end = i + len(word)
            events.append(f"{pos}:{offsets[i]}:{offsets[end]}\n")
            counts[word] += 1
            i = text.find(word, i+1)
            if 0 <= i < end:
                raise ValueError("Self-overlap incompatible with RE# single mode")
    assert all(counts.values())
    folder = out / name
    folder.mkdir(parents=True, exist_ok=True)
    files = {
        "corpus.bin": raw,
        "patterns.tsv": "".join(f"{i}\t{w}\n" for i,w in enumerate(words,1)).encode(),
        "patterns.hs": "".join(f"{i}:/{w}/\n" for i,w in enumerate(words,1)).encode(),
    }
    for filename, content in files.items():
        (folder / filename).write_bytes(content)
    probes = projection(text, words)
    print(name, len(words), offsets[-1], len(events), words[0], counts[words[0]], probes)
    return dict(family="control", source=source, bytes=len(raw), utf16=offsets[-1],
                crlf=raw.count(b"\r\n"), patterns=len(words), hits=len(events),
                self_overlap=False, spans=digest("".join(sorted(events)).encode()),
                hashes={filename:digest(v) for filename,v in files.items()},
                counts=counts, projection=probes)


if __name__ == "__main__":
    root, out = map(Path, sys.argv[1:])
    if root.resolve() == out.resolve():
        raise ValueError("Choose a separate output directory")
    specs = {name: prepare(root, out, name, *args) for name,args in INPUTS.items()}
    (out / "index.json").write_bytes((json.dumps(specs, indent=2, sort_keys=True)+"\n").encode())
