# rmatch

[![Maven Central](https://img.shields.io/maven-central/v/no.rmz/rmatch.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/no.rmz/rmatch)
[![Javadocs](https://javadoc.io/badge2/no.rmz/rmatch/javadoc.svg)](https://javadoc.io/doc/no.rmz/rmatch)
[![Main Gate](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml/badge.svg?branch=main)](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml)

**Non-backtracking multi-pattern regular expression matching for Java.**
Compile dozens to thousands of rules once and scan logs, source files, or
record streams in a single pass—returning exact `[start, end)` match spans or
zero-allocation `BitSet` rule hits.

Java 21+ · Pure Java core (zero runtime dependencies) · Non-backtracking · Optional source-built JNI SIMD modules · [Apache 2.0](LICENSE)

[Choose an API](#choose-an-api) · [When to choose rmatch](#when-to-choose-rmatch) ·
[Benchmarks](#measured-performance-and-trade-offs) · [Install](#install-from-maven-central) ·
[API reference](docs/api/reference.md)

## Why rmatch exists

In Java, `java.util.regex` backtracks and evaluates one pattern at a time.
`RE2/J` guarantees non-backtracking execution, but has no multi-pattern compiled
set—checking *N* rules requires *N* passes over the input. Native engines such
as Hyperscan and Vectorscan compile large rule sets together, but require native
packaging, report byte offsets rather than Java UTF-16 `String` offsets, and
restrict start-of-match reporting.

`rmatch` compiles many regular expressions into one reusable non-backtracking
matcher in pure Java, built for long-lived JVM services that amortize rule
compilation across many scans.

## Choose an API

The published `no.rmz:rmatch` JAR exports two pure-Java APIs in `no.rmz.rmatch`.
Choose the one matching the output you need.

### Match spans and per-rule callbacks (`Matcher`)

Use `RMatch.newSingleMatcher()` (or `RMatch.newMatcher(parallelism)` to
partition large rule sets across worker threads) when you need matched text,
half-open `[start, end)` UTF-16 offsets, Unicode input, or overlapping matches.
Every rule independently reports its longest nonempty match at each start
position:

```java
import no.rmz.rmatch.RMatch;

try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("(WARN|ERROR) [0-9]{3}", (text, start, end) ->
        System.out.println("alert: " + text.getString(start, end)));
    matcher.add("5[0-9]{2}", (text, start, end) ->
        System.out.println("5xx: " + text.getString(start, end)));
    matcher.add("user:[a-z]+", (text, start, end) ->
        System.out.println("user: " + text.getString(start + 5, end)));

    matcher.match(RMatch.stringBuffer("ERROR 503 user:alice"));
    matcher.match(RMatch.stringBuffer("WARN 404"));
}
```

The first scan reports `alert: ERROR 503`, `5xx: 503`, and `user: alice` in
unspecified order; the second reports `alert: WARN 404`.

### Detecting rules in ASCII records

Use `AsciiRuleSet` (new in `3.0.0-RC2`) when each log entry or source line
stands alone and one hit per rule per record is enough—avoiding per-match
callbacks and substring allocation:

```java
import java.util.BitSet;
import java.util.List;
import no.rmz.rmatch.AsciiRuleSet;

var patterns = List.of("(?i:error|warn)", "code=[0-9]+", "token_[a-z0-9]{16}");
String[] lines = {"ERROR code=42", "OK", "code=7 code=8"};

try (var rules = AsciiRuleSet.compile(patterns)) {
    var hits = new BitSet();
    rules.matchingRulesInto(lines[0], hits); // zero-alloc reuse: sets {0, 1}

    for (var pair : rules.matchingPairs(lines)) {
        System.out.println("line " + pair.recordIndex() + " -> rule " + pair.ruleId());
    }
}
```

- `matchingRulesInto(record, destination)` overwrites a caller-owned `BitSet` in
  tight loops; `matchingRules(record)` allocates an independent `BitSet`;
  `matchingPairs(records)` scans a batch and returns ordered `RuleHit` pairs.
- `AsciiRuleSet` uses an [ASCII record-presence grammar](docs/regex-syntax-and-semantics.md#ascii-record-presence)
  that accepts scoped flags (`(?i:...)`), named groups, and lazy quantifiers.
  To ingest third-party rule packs with partial syntax coverage, call
  `AsciiRuleSet.compileSupported(rules)` and inspect `disabledRules()`.

[Runnable examples for both APIs](docs/api/README.md) ·
[Full API reference](docs/api/reference.md) ·
[Worker counts](docs/api/reference.md#choose-the-worker-count) ·
[Buffers and streams](docs/api/reference.md#buffer-inputs-and-streams)

## When to choose rmatch

**Good fit**

- **Reused multi-pattern rule sets (dozens to 10,000+ rules):** Log routing and
  classification, secret/token pre-screening, source scanning, and dictionary or
  entity tagging where a compiled matcher is reused across many inputs.
- **Untrusted or complex pattern sets:** Finite-automaton execution eliminates
  catastrophic backtracking (ReDoS).
- **Overlapping match semantics or per-line rule sets:** `Matcher` never hides
  shorter or overlapping hits across rules (`a+` on `aaa` reports `[0,3)`,
  `[1,3)`, and `[2,3)`), while `AsciiRuleSet` reports distinct rule IDs per line.

**Use something else when**

- **Cold one-shot scans:** Building and warming a combined matcher costs more
  upfront than running a single pattern or a pre-compiled native scanner once.
- **One pattern on short strings:** `java.util.regex` is built in and simpler.
- **Capture groups, backreferences, or lookaround:** Deliberately unsupported.
  `rmatch` reports whole-match spans or rule IDs; review the
  [supported syntax and deliberate exclusions](docs/regex-syntax-and-semantics.md)
  before porting existing rules.

## Measured performance and trade-offs

All [3.0.0-RC2 benchmarks](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
verify exact match parity across engines on an Apple M2 Max (macOS ARM64) and an
AMD Ryzen 9 9950X3D (Linux x86-64) with single-worker runs, excluding file I/O
and process startup.

### 221 Gitleaks secret rules on Rust source (pure Java `AsciiRuleSet`)

We compiled all **221 content regexes from Gitleaks v8.30.1 unchanged** and
scanned 239,738 ASCII lines (7.13 MB) of Rust source from Rebar. Every engine
returned the same 14 `(line, rule)` pairs ([full Gitleaks report](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks)):

| Machine | Engine / API | Warm throughput (scans 4–12) | First scan (no setup) | Setup + 12 scans |
| --- | --- | ---: | ---: | ---: |
| Apple M2 Max | rmatch RC2 `AsciiRuleSet` batch (Java 27) | **429.3 MB/s** | 309.0 ms | **599.7 ms** |
| Apple M2 Max | rmatch RC2 `AsciiRuleSet` reusable `BitSet` (Java 27) | 405.2 MB/s | 311.1 ms | 611.7 ms |
| Apple M2 Max | Vectorscan 5.4.14 | 293.8 MB/s | **25.2 ms** | 816.1 ms |
| Apple M2 Max | C++ `RE2::Set` | 143.0 MB/s | 13,728.0 ms | 14,352.4 ms |
| AMD Ryzen 9 9950X3D | rmatch RC2 `AsciiRuleSet` batch (Java 27) | **716.5 MB/s** | 193.2 ms | **384.8 ms** |
| AMD Ryzen 9 9950X3D | rmatch RC2 `AsciiRuleSet` reusable `BitSet` (Java 27) | 653.3 MB/s | 188.7 ms | 391.2 ms |
| AMD Ryzen 9 9950X3D | Hyperscan 5.4.2 AVX2 | 461.3 MB/s | **16.5 ms** | 461.4 ms |
| AMD Ryzen 9 9950X3D | C++ `RE2::Set` | 315.8 MB/s | 9,348.0 ms | 9,633.7 ms |

Native engines ran in a separate session and were an order of magnitude faster
on scan 1 before JIT warmup, while pure-Java `AsciiRuleSet` led both warm
throughput and the complete setup + 12-scan job. This test measures regex
presence only and excludes Gitleaks path filters, entropy checks, and allowlists.

### Reuse vs. setup: 10,000-word dictionary scan (pure Java `Matcher`)

We searched *Wuthering Heights* (675 KB) for 10,000 literal words from the book
(164,429 matches). **Pure Java won the repeated scan; Vectorscan and Hyperscan
finished a short 12-scan job sooner** ([how we measured reuse](https://la3lma.github.io/rmatch-performance-measurements/story.html)):

| Machine | Engine | Time per repeat scan (scans 4–12) | Setup + 12 scans |
| --- | --- | ---: | ---: |
| Apple M2 Max | rmatch RC2, pure Java 27 | **5.10 ms** | 191.1 ms |
| Apple M2 Max | Vectorscan 5.4.14 | 5.39 ms | **162.6 ms** |
| AMD Ryzen 9 9950X3D | rmatch RC2, pure Java 27 | **3.84 ms** | 150.8 ms |
| AMD Ryzen 9 9950X3D | Hyperscan 5.4.2 AVX2 | 4.16 ms | **110.1 ms** |

In the separate Java comparison series on the same 10,000-word workload,
`RE2/J 1.8` (which runs one matcher per pattern) took `366.5 ms` per scan on AMD
(`95×` slower than pure-Java `rmatch`).

### Across 18 span workloads: pure Java and opt-in JNI SIMD

Across [18 span-reporting workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#best)
covering Loghub logs (BGL, HDFS, Thunderbird), Rust source code, dictionaries,
prose, and Chinese subtitles (median of scans 4–12, Java 21 and 27):

- **Pure Java (`no.rmz:rmatch:3.0.0-RC2`):** Beat `RE2/J 1.8` on **18 of 18**
  workloads on both machines (`1.04×` to `95×` faster on AMD), beat single-rule
  native C++ `RE2` on **15–16 of 18** and `RE# 1.0.6` (separate-rule mode) on
  **12–15 of 18**, and had the lowest scan time of all tested engines—including
  Vectorscan and Hyperscan—on both the 1,000- and 10,000-word dictionary scans.
- **With source-built [opt-in JNI SIMD modules](rmatch-jni/README.md):** For
  hot paths where scanning dominates CPU time, `rmatch-jni` provides separate
  NEON / SSSE3 / AVX-512 modules specialized for specific pattern and input
  shapes (literal sets, anchored log fields, keyword/identifier sets, and
  Latin-1 byte arrays), falling back to pure Java outside their constraints.
  With each workload paired explicitly to its factory (and both dictionaries
  running in pure Java), `rmatch` beat Vectorscan and Hyperscan AVX2 on **17 of
  18** workloads and led the entire field on **16 of 18 workloads on Apple M2
  Max** and **15 of 18 on AMD Ryzen 9 9950X3D**. An experimental rule-list
  selector ([`AcceleratedRMatch`](rmatch-jni/selector/README.md)) is also
  available on `main`.

[All RC2 results and CSVs](https://la3lma.github.io/rmatch-performance-measurements/rc2.html) ·
[Benchmark runners and adapters](https://github.com/la3lma/rmatch-benchmarks) ·
[Optional JNI and Vector accelerators](docs/api/reference.md#optional-accelerators) ·
Experimental pure Java [suffix searches](rmatch-suffix/README.md) and [whole-line searches](rmatch-lines/README.md)

## Install from Maven Central

[`3.0.0-RC2`](https://central.sonatype.com/artifact/no.rmz/rmatch/3.0.0-RC2)
adds `AsciiRuleSet` and [expanded bracket/escape syntax](docs/release-notes-3.0.0-RC2.md).
[`2.0.0`](https://central.sonatype.com/artifact/no.rmz/rmatch/2.0.0) is the
latest stable release.

**Maven**

```xml
<dependency>
  <groupId>no.rmz</groupId>
  <artifactId>rmatch</artifactId>
  <version>3.0.0-RC2</version>
</dependency>
```

**Gradle (Kotlin DSL)**

```kotlin
repositories { mavenCentral() }
dependencies { implementation("no.rmz:rmatch:3.0.0-RC2") }
```

For JPMS modules, add `requires no.rmz.rmatch;` to `module-info.java`. See the
[standalone Maven project example](docs/api/reference.md#copy-paste-example).

### Try RC2 in JShell

<details>
<summary><strong>Run a quick scan in JShell (no build tool required)</strong></summary>

[Download `rmatch-3.0.0-RC2.jar`](https://repo.maven.apache.org/maven2/no/rmz/rmatch/3.0.0-RC2/rmatch-3.0.0-RC2.jar)
and launch JShell with JDK 21 or newer:

```sh
jshell --class-path rmatch-3.0.0-RC2.jar
```

Paste either example from [Choose an API](#choose-an-api), or test a quick rule:

```java
import no.rmz.rmatch.RMatch;
try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("find [a-z]+", (text, start, end) ->
        System.out.println(text.getString(start, end)));
    matcher.match(RMatch.stringBuffer("Can you find me?"));
}
```

You should see `find me`. Type `/exit` to quit.

</details>

## Feedback before 3.0.0

Testing RC2 against real rule packs before `3.0.0` finalizes is especially
valuable—try `AsciiRuleSet.compileSupported(yourRules)` or a multi-pattern
`Matcher` workload and [open an issue](https://github.com/la3lma/rmatch/issues/new)
with any rejected syntax shapes, unexpected match behavior (smallest pattern and
input that reproduce it), or workload measurements. Improvements to competitor
adapters in [`rmatch-benchmarks`](https://github.com/la3lma/rmatch-benchmarks)
are equally welcome.

[Release notes](docs/release-notes-3.0.0-RC2.md) · [Changelog](CHANGELOG.md) ·
[Contributing](CONTRIBUTING.md) ·
[Performance workflow](docs/api/reference.md#developer-performance-workflow)
