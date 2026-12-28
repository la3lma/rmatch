# rmatch 3.0.0-RC2 release notes

Use `no.rmz:rmatch:3.0.0-RC2` with Java 21 or newer. The core library
remains pure Java with no third-party runtime dependencies. Its module
name is `no.rmz.rmatch`. Existing span callers can keep their API calls.
Review the syntax changes below before upgrading.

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

The [benchmark reports](https://la3lma.github.io/rmatch-performance-measurements/)
identify the measured revisions. The [record study](https://la3lma.github.io/rmatch-performance-measurements/gitleaks.html)
compares the three record APIs. [JNI](../rmatch-jni/README.md) and the
[Vector API experiment](../rmatch-vector/README.md) require separate builds
and explicit opt-in. Use the pure Java results for the Maven artifact.
The [benchmark runners](https://github.com/la3lma/rmatch-benchmarks) are public.
