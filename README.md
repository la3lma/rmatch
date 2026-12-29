# rmatch

[![Maven Central](https://img.shields.io/maven-central/v/no.rmz/rmatch.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/no.rmz/rmatch)
[![Javadocs](https://javadoc.io/badge2/no.rmz/rmatch/javadoc.svg)](https://javadoc.io/doc/no.rmz/rmatch)
[![Main Gate](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml/badge.svg?branch=main)](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml)

Search text for many regular expressions at once. Reuse the compiled
patterns across documents and get the longest nonempty match for
each pattern at each start. Matches can overlap.

**Java 21+** · Pure Java · No third-party runtime dependencies ·
[Stable 2.0.0](https://central.sonatype.com/artifact/no.rmz/rmatch/2.0.0) ·
[Try 3.0.0-RC2](https://central.sonatype.com/artifact/no.rmz/rmatch/3.0.0-RC2)

Use `Matcher` for positions and matched text. If you only need to know
which rules fired on each ASCII log line, RC2 adds `AsciiRuleSet`.
[Try “find me” in JShell](#try-rc2-in-jshell), [run both examples](docs/api/README.md) or
[check the syntax changes before upgrading](docs/release-notes-3.0.0-RC2.md).
The stable API and documented matching semantics follow semantic versioning.

**[One book, 10,000 words, two winners](https://la3lma.github.io/rmatch-performance-measurements/story.html)**

Which is faster on *Wuthering Heights*, the Java JAR or a native scanner?
The answer changed when we included setup and the first few scans.

[Compare all 18 workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html) ·
[See 221 Gitleaks rules on Rust source](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks) ·
[Review the benchmark code](https://github.com/la3lma/rmatch-benchmarks)

[Optional JNI matchers](rmatch-jni/README.md) accelerate selected String searches
and exact literal sets over Latin-1 bytes. The [Vector API experiment](rmatch-vector/README.md)
accepts predecoded UTF-16 arrays. Both require separate builds and explicit opt-in.

## Try RC2 in JShell

With JDK 21 or newer, [download the RC2 JAR from Maven Central](https://repo.maven.apache.org/maven2/no/rmz/rmatch/3.0.0-RC2/rmatch-3.0.0-RC2.jar)
and start JShell in the directory containing the file.

```sh
jshell --class-path rmatch-3.0.0-RC2.jar
```

Paste this into JShell.

```java
import no.rmz.rmatch.RMatch;
try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("find [a-z]+", (text, start, end) ->
        System.out.println(text.getString(start, end)));
    matcher.match(RMatch.stringBuffer("Can you find me?"));
}
```

You should see `find me`. Type `/exit` to quit. If the output is different,
[let us know](https://github.com/la3lma/rmatch/issues/new) which JDK and operating system you used.

## Questions, Bugs, and Feedback

Found a bug, an API problem, confusing syntax, or a result you cannot
reproduce? Please open an issue in the
[rmatch GitHub issue tracker](https://github.com/la3lma/rmatch/issues). Include
the smallest pattern set and input that demonstrate the problem, plus your Java
and rmatch versions. Questions and critical feedback are welcome too.

For a faster engine adapter or a workload we have missed,
[open a benchmark issue](https://github.com/la3lma/rmatch-benchmarks/issues/new)
or [send a pull request](https://github.com/la3lma/rmatch-benchmarks).
A small public input, its patterns and the expected matches are enough to start.

## Why Use rmatch?

rmatch lets many patterns share a scan of the same text. The benefit is
greatest when you register the patterns once and reuse the matcher.
For a single scan, registration can cost more time than the search saves.

### How much does reuse matter?

The pure Java RC2 JAR searched *Wuthering Heights* for 10,000 literal
dictionary entries and reported 164,429 substring matches. On both machines the Java 27
matcher took less time per repeated scan. Count setup and all twelve
scans together and the native scanner finished first.

| Machine | Fastest native rival | Repeated scan, Java / native | Setup + 12 scans, Java / native |
| --- | --- | ---: | ---: |
| Apple M2 Max | Vectorscan 5.4.14 | **5.10** / 5.39 ms | 191.1 / **162.6** ms |
| AMD Ryzen 9 9950X3D | Hyperscan 5.4.2 AVX2 | **3.84** / 4.16 ms | 150.8 / **110.1** ms |

Each cell compares medians over four paired blocks with one worker.
Repeated time uses scans 4–12. Job time includes pattern setup and all
twelve scans, excluding process launch and file I/O. The entries came
from the book itself. This case exercises the dictionary fast path.

Across the [18 RC2 workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#best),
pure Java recorded lower repeated-scan medians than RE2/J 1.8 on all 18
on both machines and both JDKs. The RE2/J adapter runs one matcher per
pattern. Pure Java led the full field on the two dictionaries.
With the separate JNI add-ons enabled, rmatch led on 16 workloads on
Apple and 15 on AMD. Both dictionaries still ran in Java.

These are measurements of specific implementations and inputs.
[Inspect the comparison](https://la3lma.github.io/rmatch-performance-measurements/story.html#review)
and suggest a faster way to produce the same matches.

<details>
<summary>Earlier measurements, including setup costs and the July replay</summary>

The following table is a historical snapshot of the RC1 work.

We measured the [December 2026 development build](https://github.com/la3lma/rmatch/commit/714f3b393d7dfa125266a30c5aa2a431aa2a9a9a)
on 18 workloads covering logs, source code, books, subtitles and dictionaries.
The 3.0 candidate includes these optimizations. The stable 2.0.0 release predates them.

Each cell counts the workloads where rmatch had a lower median time than
the named engine. All engines used one worker.

| Comparison | Setup + 1 scan | Setup + 12 scans | Per scan, scans 4–12 |
| --- | ---: | ---: | ---: |
| RE2/J on Apple M2 Max | 7/18 | 15/18 | 18/18 |
| RE2/J on AMD Ryzen 9 9950X3D | 6/18 | 15/18 | 18/18 |
| RE# on Apple M2 Max | 18/18 | 18/18 | 15/18 |
| RE# on AMD Ryzen 9 9950X3D | 18/18 | 18/18 | 15/18 |

The last column excludes setup. A narrow lead counts the same as a large
one. On Linux, the Sherlock Holmes search with no matches took 0.284 ms
with rmatch and 0.286 ms with RE2/J. Searching *Wuthering Heights* for
10,000 literal words took 3.98 ms with rmatch and 367 ms with RE2/J.
The RE2/J harness scans the text separately for each pattern.

[Explore the benchmarks](https://la3lma.github.io/rmatch-performance-measurements/)
or [see the timings behind this table](docs/benchmark-plots/december-2026/single-worker.csv).

### What happens at 1,000 to 10,000 patterns?

In July, rmatch 1.9.6 pulled ahead of RE2/J at 5,000 to 7,500 patterns.
When we replayed those 20 synthetic cases, the December build had a lower
median scan time than RE2/J in **all 20 on each machine**, starting at
1,000 patterns. Each engine kept its own worker count from July’s Linux
tuning sweep, so the CPU budgets differed.

![RE2/J scan time divided by rmatch scan time for 8 and 50 MiB inputs, ranging from 3.0× to 77.7× on macOS and 1.5× to 28.6× on Linux](docs/benchmark-plots/december-2026/replay.svg)

These inputs have long stretches of padding and distinct literal prefixes.
Across the 20 cases, the geometric mean speedup over the 2.0.0
implementation was 7.34× on macOS and 7.20× on Linux. Single-threaded
Hyperscan led all 20 Linux cases.

[See the method, worker counts, release comparison and original charts](docs/benchmark-plots/december-2026/README.md).

</details>

### When to choose rmatch

- You have hundreds, thousands, or tens of thousands of patterns.
- You apply the same pattern set to large buffers or many large documents.
- You care more about aggregate scanning throughput than PCRE-compatible syntax
  breadth.
- You can work within a regular-language subset and do not need captures,
  backreferences, or lookaround.

When contributing to rmatch development, performance regression testing is part
of the work: almost all plausible matcher improvements are not improvements
until measured against the same inputs with the same correctness expectations.
The branch-vs-`main` protocol lives in
[docs/performance-regression-testing.md](docs/performance-regression-testing.md).

## Use from Maven Central

The examples below use the stable version, `2.0.0`. To test the release
candidate, substitute `3.0.0-RC2` for the dependency version in Maven or Gradle.
Both versions support the span example below. The ASCII record example requires RC2.

Add rmatch to an existing Maven project:

```xml
<dependency>
  <groupId>no.rmz</groupId>
  <artifactId>rmatch</artifactId>
  <version>2.0.0</version>
</dependency>
```

`2.0.0` is compiled with `--release 21`, so consumers should use Java 21 or
newer. Maven Central also publishes source and Javadoc artifacts for IDEs and
API browsers.

For Gradle:

```kotlin
dependencies {
    implementation("no.rmz:rmatch:2.0.0")
}
```

## Copy-Paste Example

For a scratch project, create this structure:

```text
rmatch-demo/
  pom.xml
  src/main/java/Example.java
```

For a complete scratch project, use this full `pom.xml`:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>demo</groupId>
  <artifactId>rmatch-demo</artifactId>
  <version>1.0.0</version>

  <properties>
    <maven.compiler.release>21</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>

  <dependencies>
    <dependency>
      <groupId>no.rmz</groupId>
      <artifactId>rmatch</artifactId>
      <version>2.0.0</version>
    </dependency>
  </dependencies>
</project>
```

Put this in `src/main/java/Example.java`. It registers two patterns once, scans
one buffer, and prints both matches.

```java
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;

public class Example {
  public static void main(String[] args) throws Exception {
    try (Matcher matcher = RMatch.newMatcher()) {
      matcher.add("ERROR|WARN", (buffer, start, end) -> {
        System.out.println("log-level match: " + buffer.getString(start, end));
      });

      matcher.add("user:[a-z]+", (buffer, start, end) -> {
        System.out.println("user token match: " + buffer.getString(start, end));
      });

      matcher.match(RMatch.stringBuffer("INFO user:alice WARN disk nearly full"));
    }
  }
}
```

Run it:

```bash
mvn -q compile exec:java -Dexec.mainClass=Example
```

Expected output contains both lines. Callback order is deliberately
unspecified, even for a single-engine matcher; the production matcher may also
invoke actions concurrently:

```text
user token match: user:alice
log-level match: WARN
```

`RMatch.newMatcher()` creates the recommended production matcher. Matchers are
`AutoCloseable`; closing releases the worker threads a partitioned matcher
owns, so try-with-resources is the natural usage pattern. The callback
receives the matched buffer and half-open `[start, end)` offsets — the same
convention as `String.substring`, so the matched text is exactly
`buffer.getString(start, end)` and its length is `end - start`. rmatch
reports the longest match for each start position; overlapping matches from
different start positions may therefore be reported.

A matcher has a build-then-use lifecycle. Register every pattern before the
first call to `match()`; that first scan permanently freezes registration.
Create a replacement matcher when the rule set changes. Registering the same
`Action` object more than once for one pattern is idempotent. Two distinct
action objects remain distinct even if their `equals()` methods consider them
equal, and both are invoked for each reported match. If result order matters,
collect the callbacks and sort them explicitly.

The automatic matcher uses a hardware-based heuristic intended as a sensible
starting point, not as the best setting for every workload. Applications that
know their deployment can select the parallelism explicitly:

```java
try (Matcher matcher = RMatch.newMatcher(384)) {
    // Register patterns and scan buffers as usual.
}
```

The argument is the number of pattern partitions and the maximum number of
concurrent workers. Supported values range from `1` through `1024`; `1` uses
the single-engine matcher without a worker pool. The deliberately high ceiling
leaves room for current high-end workstations and servers, including machines
with hundreds of hardware threads. Each partition scans the same buffer with
its share of the patterns, so more workers also consume more memory bandwidth
and can make smaller workloads slower. Measure with representative patterns
and corpora rather than assuming that the largest available value is best.

`Matcher.add` throws `RegexpParserException` when a pattern is outside the
supported syntax subset, so unsupported constructs fail loudly at
registration time, never silently at match time.

### Knowing which pattern matched

The callback does not carry a pattern identifier; the action itself is the
identity. Register one action per pattern and let the closure capture
whatever identity you need:

```java
for (Rule rule : rules) {
  matcher.add(rule.pattern(), (buffer, start, end) ->
      hits.add(new Hit(rule.id(), start, end)));
}
```

Actions may run concurrently on a partitioned matcher, so collect into a
thread-safe structure (`LongAdder`, a concurrent collection, or a
synchronized block). No callback order is guaranteed.

For one small pattern against one small string, `java.util.regex` is usually the
simpler tool. rmatch is for many-pattern workloads where avoiding a separate
regex search for every pattern matters.

## Buffer Inputs and Streams

The public input helpers are named `RMatch.stringBuffer(...)`. That is an
intentional choice, not an accident of the example code: these helpers read the
whole input into a `String` and match over that materialized text.

rmatch buffers are pure content: a `Buffer` answers `hasCharAt(pos)`,
`charAt(pos)`, and `getString(start, stop)`, and holds no iteration state.
Engines keep their own cursors, which is how the partitioned matcher scans one
buffer from several threads — implementations must tolerate concurrent
readers, which immutable content does trivially. Match callbacks receive start
and end offsets, and user code commonly asks the buffer for the matched text
by offset, so content must be replayable within whatever retention window the
implementation documents.

If your input starts as a file, `Reader`, or `InputStream`, the convenience
overloads can read and decode it for you:

```java
Buffer fromString = RMatch.stringBuffer("plain text");
Buffer fromPath = RMatch.stringBuffer(path, StandardCharsets.UTF_8);
Buffer fromReader = RMatch.stringBuffer(reader);
Buffer fromStream = RMatch.stringBuffer(inputStream, StandardCharsets.UTF_8);
```

All of these forms still materialize the whole input as a `String`. The
`Buffer` contract deliberately has no total-length method: end of input is the
positional question `hasCharAt(pos)`, which a bounded-window implementation
over a long or streaming input can answer by fetching more data, restricting
`getString` to its documented lookback window. rmatch does not ship such an
adapter yet, but the interface is shaped so that it stays possible.

The escape hatch is deliberately simple: `Buffer` is public, and
`Matcher.match(Buffer)` accepts any implementation. If you want to experiment
with a file-backed, windowed, mmap-backed, or otherwise specialized input
adapter, implement `Buffer` and pass it directly to the matcher. The contract
is three methods: character lookup by position, substring lookup by half-open
range, and a positional end-of-input probe — plus tolerance for concurrent
readers.

## Detecting rules in ASCII records

In **3.0.0-RC2**, `AsciiRuleSet` finds the rules
present in each complete ASCII record without a line feed. It returns
zero-based rule IDs, including separate IDs for duplicate expressions.

| Method | Use it when |
|---|---|
| `matchingRules(record)` | You want a new, independently mutable `BitSet` to keep. |
| `matchingRulesInto(record, destination)` | You can reuse a caller-owned `BitSet`. A miss clears it. |
| `matchingPairs(records)` | You want an immutable list of matching record and rule IDs, ordered by both indices. |

[Run the examples](docs/api/README.md#find-rule-ids-without-retaining-spans)
or see [record syntax and limits](docs/regex-syntax-and-semantics.md#ascii-record-presence).
The following syntax section describes the ordinary span matcher.

## Supported Syntax

The parser intentionally supports a reduced regular-expression language. This
is not a drop-in replacement for `java.util.regex` or PCRE.

- Literal text: `abc`
- Concatenation: `ab` (implicit)
- Alternation: `a|b`
- Quantifiers on the previous atom: `?`, `*`, `+`
- Counted quantifiers: `{m}`, `{m,n}`, `{m,}` (expansion capped at 1000)
- Grouping: `( ... )` and `(?: ... )` (equivalent; there are no captures)
- Any single character: `.` (matches every character, including newline)
- Character classes: `[abc]`, ranges `[a-z]`, negated classes `[^abc]`
- New in 3.0.0-RC2, ASCII POSIX classes such as
  `[[:alnum:]]`, complemented class members and two-digit hex escapes such as `\x41`.
- Shorthand classes: `\d`, `\D`, `\w`, `\W`, `\s`, `\S`
- Escapes: `\\`, `\.`, `\*`, `\+`, `\?`, `\[`, `\(`, `\n`, `\t`, `\r`, `\f`
- Line anchors: `^` and `$` in line-oriented mode. `^` matches at buffer start
  and after `\n`; `$` matches at EOF and before `\n`.
- Word boundaries: `\b` and `\B` using ASCII word semantics aligned with
  `\w`: letters, digits, and underscore are word characters.
- Pattern-prefix flags: `(?i)` for case-insensitive matching; `(?s)` is
  accepted because `.` is already DOTALL. Programmatic registration can use
  `matcher.add(pattern, Set.of(PatternFlag.CASE_INSENSITIVE), action)`
  instead of splicing prefixes into pattern strings

## Important Limitations

These constructs are not part of the supported surface:

- Pure zero-width patterns such as `^$` are not yet part of the public support
  contract; match reporting currently assumes consumed spans.
- Lookaround: `(?=...)`, `(?!...)`, `(?<=...)`, `(?<!...)`
- Backreferences and capture-group features
- Scoped inline flags such as `a(?i)b`
- `MULTILINE` mode and a non-DOTALL `.` toggle

Backreferences are intentionally out of scope because they are non-regular.
The normative syntax and match-reporting contract, including longest-match
and overlap behavior, is in
[docs/regex-syntax-and-semantics.md](docs/regex-syntax-and-semantics.md).

## Release Notes and Roadmap

- [Choosing an API](docs/api/README.md) gives runnable span and record examples.
- [CHANGELOG.md](CHANGELOG.md) records changes by version.
- [3.0.0-RC2 release notes](docs/release-notes-3.0.0-RC2.md) cover the
  ASCII record API, syntax changes and search fixes.
- [3.0.0-RC1 release notes](docs/release-notes-3.0.0-RC1.md) cover the
  search optimizations, memory fixes and changes to character classes.
- [docs/release-notes-2.0.0.md](docs/release-notes-2.0.0.md) contains
  the user-facing release notes for the first stable 2.0 release.
- [docs/regex-syntax-and-semantics.md](docs/regex-syntax-and-semantics.md)
  defines the current syntax and matching behavior.
- [docs/release.md](docs/release.md) documents the Maven Central release lane.
- [docs/maven-central-release-checklist.md](docs/maven-central-release-checklist.md)
  tracks the current release checklist.
- [docs/regex-syntax-roadmap.md](docs/regex-syntax-roadmap.md) tracks possible
  work beyond the stable 2.0 surface.

## Repository Layout

- [rmatch/](rmatch/) contains the public library artifact `no.rmz:rmatch`.
- [rmatch-tester/](rmatch-tester/) contains local performance and experiment
  tooling; it is not part of the Maven Central release lane.
- [rmatch-benchmarks](https://github.com/la3lma/rmatch-benchmarks) contains the
  public runners and comparison adapters. Send benchmark changes there.

## Developer Performance Workflow

Use the [benchmark repository](https://github.com/la3lma/rmatch-benchmarks)
to inspect the workload definitions and reproduce measurements.
The [RE# review guide](https://github.com/la3lma/rmatch-benchmarks/blob/main/tools/occasional/resharp/REVIEW.md)
describes rule identity, overlapping spans, grouping and timing boundaries.
For matcher changes, follow the [branch comparison protocol](docs/performance-regression-testing.md).
Keep the inputs, expected results, runtime versions and worker counts fixed
across candidate and baseline runs.
