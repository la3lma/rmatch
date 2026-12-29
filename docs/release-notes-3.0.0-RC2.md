# rmatch 3.0.0-RC2 release notes

Use `no.rmz:rmatch:3.0.0-RC2` with Java 21 or newer. The core library
remains pure Java with no third-party runtime dependencies. Its module
name is `no.rmz.rmatch`. Existing span callers can keep their API calls.
Review the syntax changes below before upgrading.

## Highlights

- **High-throughput ASCII record matching (`AsciiRuleSet`):** Identify which
  rules fired per line via fresh `BitSet`s, zero-allocation reusable `BitSet`s,
  or batch `(recordIndex, ruleId)` pairs, plus `compileSupported` diagnostics
  for third-party rule packs. Compiled all 221 Gitleaks v8.30.1 content regexes
  unchanged and reached **429.3 MB/s** on Apple M2 Max and **716.5 MB/s** on
  AMD Ryzen 9 9950X3D in pure Java 27 (scans 4–12).
- **Expanded regex syntax and faster repeated span scans:** Fixed quantified
  POSIX classes (`[[:alnum:]]{14}`), added `\xHH` escapes and complemented
  bracket unions, and added candidate gap-skipping and shared single-pattern
  transitions—beating `RE2/J 1.8` in **18 of 18** repeated-scan workloads on
  both Apple M2 Max and AMD Ryzen 9 9950X3D across Java 21 and 27.
- **Clean module boundary:** Moved the experimental Vector API UTF-16 array
  matcher out to `rmatch-vector` alongside the opt-in source-built
  [`rmatch-jni`](../rmatch-jni/README.md) SIMD modules so the published Maven
  Central artifact requires zero incubator or native flags.

## Find rules in ASCII records

If you only need to know which rules matched each log entry, compile an
`AsciiRuleSet` once and submit one complete ASCII record per string.
Line feeds and non-ASCII characters are rejected. Each rule must consume
at least one character. Duplicate rules keep their original zero-based IDs.

| Result needed | Method |
| --- | --- |
| An independent mutable set of rule IDs | `matchingRules(record)` |
| A caller-owned `BitSet` to reuse, cleared on a miss | `matchingRulesInto(record, destination)` |
| Ordered `RuleHit(recordIndex, ruleId)` pairs for a batch | `matchingPairs(records)` |

`compile` rejects unsupported rules. With `compileSupported`, check
`disabledRules()` for skipped rules and reasons. Registration of a translated
rule can still fail the whole compilation. Use `Matcher` for positions,
matched text or overlapping starts. The two APIs have
[different grammars](regex-syntax-and-semantics.md#ascii-record-presence).
[Run both examples](api/README.md#run-both-examples) to compare the results.

## Check these expressions when upgrading

The examples use regex notation. Double each backslash in a Java string literal.

- `[[:alnum:]]{14}` now applies the repeat to the entire ASCII class.
  An unknown POSIX class name fails registration.
- Bracket unions accept complemented members. `\x41` matches `A`.
  Check rules that escape punctuation or use hexadecimal escapes.
- A prefix filter could miss the literal brackets in `[ab].*\[ab\]`.
  It now finds `a[ab]`. Verification also avoids rereading text outside
  a forward reader’s retained window.
- If upgrading from 2.0.0, also check the [RC1 changes to hyphens and range endpoints](release-notes-3.0.0-RC1.md#check-your-character-classes).

## Search and measurement

Eligible single-expression searches share transitions while retaining the
history of each overlapping start. The matcher can also skip inactive gaps
between candidate positions. The benefit depends on the expressions and input.

The [3.0.0-RC2 benchmark report](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
identifies the measured revisions (`dbce5335`). Its
[Gitleaks section](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks)
(and the expanded [record API study](https://la3lma.github.io/rmatch-performance-measurements/gitleaks.html))
compares the three `AsciiRuleSet` methods against native scanners.
[JNI](../rmatch-jni/README.md) and the
[Vector API experiment](../rmatch-vector/README.md) require separate builds
and explicit opt-in. Use the pure Java results for the Maven artifact.
The [benchmark runners](https://github.com/la3lma/rmatch-benchmarks) are public.
