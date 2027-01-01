# Why should I use rmatch?

[![Maven Central](https://img.shields.io/maven-central/v/no.rmz/rmatch.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/no.rmz/rmatch)
[![Javadocs](https://javadoc.io/badge2/no.rmz/rmatch/javadoc.svg)](https://javadoc.io/doc/no.rmz/rmatch)
[![Main Gate](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml/badge.svg?branch=main)](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml)

**Does your Java code loop over a list of `Pattern`s to find every rule that matched?**

rmatch compiles your rules into one matcher and checks them together in a
single pass, without backtracking. Each rule keeps its own identity, even
when two rules match the same text.

**On repeat scans, rmatch was 1,151× to 1,292× faster than a loop over
precompiled JDK regexes** across two machines and Java 21 and 27. Both
returned the same 14 line–rule pairs for 221 Gitleaks rules on 239,738
lines of Rust source.

On an Apple M2 Max with Java 27, rmatch was **1,292× faster** on repeat
scans (17.31 ms versus 22.43 s). Including setup and the first scan, it
was **52.81× faster** (423 ms versus 22.36 s).
[How we measured it](#how-much-time-does-that-save)

**Java 21+ · Pure Java · No runtime dependencies** · [Apache 2.0](LICENSE)

[Try it in JShell](#try-rc2-in-jshell) · [Install](#install-from-maven-central) ·
[When to choose rmatch](#when-to-choose-rmatch) ·
[Choose an API](#choose-an-api) · [Check your regex syntax](docs/regex-syntax-and-semantics.md) ·
[Try your own rules](#try-your-own-rules) · [Benchmarks](#measured-performance-and-trade-offs) ·
[API reference](docs/api/reference.md)

For example, `ERROR 503` goes to the incident log **and** increments the
HTTP 5xx count. Both rules fire on the same line.

The examples use **3.0.0-RC2**, a release candidate. Start with `AsciiRuleSet`
for single-line ASCII records or `Matcher` for Unicode text and match positions.
You can still [use Java regexes for captures, backreferences and lookaround](#keep-your-java-regexes)
on selected hits.

## When to choose rmatch

### Why not just use `java.util.regex`?

For a yes or no answer, a single pattern with `|` may be enough.
To get every matching rule, you can loop over precompiled Java patterns.
That works well for a few rules. With 200 rules, the loop runs 200 separate
searches for each new line.

With rmatch, each rule keeps its own identity. You can add a destination
without rewriting a long alternation or renumbering its capture groups.
The matcher also avoids catastrophic backtracking on difficult inputs.

Here’s the per-line code for both approaches. The JDK loop reuses one
matcher per rule. Both examples fill the same caller-owned `BitSet`.

```java
// java.util.regex — one matcher per precompiled Pattern
hits.clear();
for (int i = 0; i < matchers.size(); i++) {
    if (matchers.get(i).reset(line).find()) {
        hits.set(i);
    }
}
```

```java
// rmatch — one AsciiRuleSet compiled from the supported rules
rules.matchingRulesInto(line, hits);
```

## Try RC2 in JShell

Download [rmatch-3.0.0-RC2.jar](https://repo.maven.apache.org/maven2/no/rmz/rmatch/3.0.0-RC2/rmatch-3.0.0-RC2.jar).
From the download directory, run this with JDK 21 or later.

```sh
jshell --class-path rmatch-3.0.0-RC2.jar
```

Paste this example. Each line has a level followed by a status code.

```java
import java.util.List;
import no.rmz.rmatch.AsciiRuleSet;

var routes = List.of("incident-log", "5xx-count");
try (var rules = AsciiRuleSet.compile(List.of("^ERROR\\b", "\\b5[0-9]{2}$"))) {
    for (var line : List.of("ERROR 503", "WARN 503", "INFO 200")) {
        System.out.println(rules.matchingRules(line).stream()
            .mapToObj(routes::get).toList());
    }
}
```

```text
[incident-log, 5xx-count]
[5xx-count]
[]
```

`matchingRules` returns a `BitSet`. Bit 0 means the first rule matched, bit 1
the second. Use those indices to look up actions, subscriptions or policy
names. Each rule appears at most once per record, however often it matches.

Compile the rules once and reuse them across requests. Calls on the same
`AsciiRuleSet` are serialized. Give each concurrent caller its own destination
`BitSet` when using `matchingRulesInto`. Close the set when you're done to
release its transition cache.

Each input must be one ASCII record. Non-ASCII characters or a line feed
cause `IllegalArgumentException`.

[Add `no.rmz:rmatch:3.0.0-RC2` with Maven or Gradle](#install-from-maven-central)

## Choose an API

| What you need | Start here |
| --- | --- |
| Which rules matched each ASCII record, without line feeds | [`AsciiRuleSet`](docs/api/reference.md#detecting-rules-in-ascii-records) in 3.0.0-RC2 |
| Matched text, UTF-16 positions, Unicode input or overlapping matches | [`Matcher`](docs/api/README.md#report-every-matching-start) in stable 2.0.0 or RC2 |
| Captured fields, backreferences or lookaround | `java.util.regex`, alone or alongside rmatch |

### Detecting rules in ASCII records

Use `matchingRules` for a fresh `BitSet`, `matchingRulesInto` to reuse one
and `matchingPairs` to get ordered line–rule pairs across a batch.
The [ASCII record grammar](docs/regex-syntax-and-semantics.md#ascii-record-presence)
supports scoped flags, named groups and lazy quantifiers.

[Runnable examples for both APIs](docs/api/README.md) ·
[Worker counts](docs/api/reference.md#choose-the-worker-count) ·
[Buffers and streams](docs/api/reference.md#buffer-inputs-and-streams)

## Try your own rules

Replace the example list with your own patterns. `compileSupported` skips
unsupported rules and keeps the original IDs of the ones it can run.
Inspect `disabledRules()` before relying on the results.

```java
var yourRules = List.of("ERROR", "([a-z]+) \\1");
try (var check = AsciiRuleSet.compileSupported(yourRules)) {
    System.out.println(check.disabledRules());
    System.out.println(check.matchingRules("ERROR 503"));
}
```

```text
{1=Unsupported escape '\1'}
{0}
```

Rule 1 uses a backreference. Rule 0 still runs and matches the line.
Use `AsciiRuleSet.compile(yourRules)` when every rule must be accepted.

If your rules are files you control at build time, the optional
[offline record compiler](rmatch-record-compiler/) on `main` can translate
fixed-width lookaround at the edges of a rule. For example, `(?<=ERROR )503`
detects a 503 after `ERROR `. Keep using the ordinary JAR at runtime.
The runtime parser still rejects lookaround.

Start with a few inputs whose answers you know. Compare the rules that fire
with your existing implementation, then measure setup and scanning over
the number of inputs you actually expect to process.

## Keep your Java regexes

Use rmatch to find candidates, then run your original Java regex on the
hits that need a closer look. Choose a first check that catches every
possible match.

Suppose you want `503` only when it follows `ERROR `. The rmatch rule finds
the code. Java checks the lookbehind on the original line so it can see
what came before the code. Paste this into the same JShell session.

```java
import java.util.regex.Pattern;

var afterError = Pattern.compile("(?<=ERROR )503\\b");
try (var rules = AsciiRuleSet.compile(List.of("\\b503\\b"))) {
    for (var line : List.of("ERROR 503", "WARN 503", "INFO 200")) {
        if (rules.matchingRules(line).get(0) && afterError.matcher(line).find()) {
            System.out.println(line);
        }
    }
}
```

Only `ERROR 503` prints. Java checks both lines containing `503` and skips
`INFO 200`. With many rules, you can use each hit's ID to select the Java
pattern that needs to run.

For a backreference, rmatch can select two-word records with
`^[a-z]+ [a-z]+$`. Java's `Pattern.compile("([a-z]+) \\1")` then accepts
`retry retry` and rejects `retry later` when you call `matches()`.

### What if I need the matched text?

Use `Matcher` to get the whole match and its positions. In rmatch,
`(ERROR|WARN)` and `(?:ERROR|WARN)` both group alternatives without capturing
them. Here one rule finds the alert and another finds the code inside it.

```java
import no.rmz.rmatch.RMatch;

try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("\\b(?:ERROR|WARN) [0-9]{3}\\b", (text, start, end) ->
        System.out.println(text.getString(start, end)));
    matcher.add("\\b5[0-9]{2}\\b", (text, start, end) ->
        System.out.println(text.getString(start, end)));
    matcher.match(RMatch.stringBuffer("request 17: ERROR 503"));
}
```

You get `ERROR 503` and `503`, in either order. With a single Java pattern
`\b(?:ERROR|WARN) [0-9]{3}\b|\b5[0-9]{2}\b`, ordinary `find()` resumes after
the alert and skips the code inside it.

If you need the level and status separately, compile
`Pattern.compile("(ERROR|WARN) ([0-9]{3})")` once. Apply it to the whole
alert in the first callback. After `matches()`, `group(1)` gives you `ERROR`
and `group(2)` gives you `503`.

## Measured performance and trade-offs

### What about a few hundred rules?

We checked 239,738 ASCII lines of Rust source against all 221 content
expressions from Gitleaks v8.30.1. rmatch compiled the original expressions
unchanged. The JDK needed equivalent spellings for two.

Both returned the same 14 line–rule pairs. Six lines matched
`generic-api-key` and eight matched `sourcegraph-access-token`. The rule ID
tells you which check flagged each line.
[See the rules and expected results](https://github.com/la3lma/rmatch-benchmarks/blob/main/tools/jdk/fixtures/README.md)

The test covers regex presence. A full secrets scan also checks paths,
entropy and allowlists.

### How much time does that save?

We compared pure Java **3.0.0-RC2** with a loop over precompiled
`java.util.regex.Pattern` objects, reusing one JDK matcher per rule.
The table shows repeat scans on **Java 27**, with JNI off. Each time is the
median of four JVMs' median scan times after warmup.

| Search | Apple M2 Max, JDK | Apple, rmatch | AMD 9950X3D, JDK | AMD, rmatch |
| --- | ---: | ---: | ---: | ---: |
| 221 Gitleaks rules | 22.43 s | 17.31 ms | 12.51 s | 10.87 ms |
| 1,000 words in *Wuthering Heights* | 922.6 ms | 1.013 ms | 539.5 ms | 0.5535 ms |
| 10,000 words in the same book | 7.718 s | 6.324 ms | 4.633 s | 4.550 ms |

**How much faster was rmatch on the 221 Gitleaks rules?**

| Machine | Java | Repeat scan | Setup + first scan |
| --- | ---: | ---: | ---: |
| Apple M2 Max | 21 | **1,286×** | 45.77× |
| Apple M2 Max | 27 | **1,292×** | 52.81× |
| AMD Ryzen 9 9950X3D | 21 | **1,189×** | 44.55× |
| AMD Ryzen 9 9950X3D | 27 | **1,151×** | 46.81× |

Each speedup is the median of four paired ratios of JDK time to rmatch
time. Dividing the rounded times above can give a slightly different result.

For Gitleaks, both sides fill a reusable `BitSet` for each line. rmatch uses
`matchingRulesInto`. For the book, both returned the same 164,429 spans in
the 10,000-word search. We checked every word ID and both offsets, including
overlapping matches.

**The JDK was quicker to set up.** For the 221 rules on Apple, setup took 11.64 ms
with the JDK and 124 ms with rmatch. Including setup and the first scan, the
times were 22.36 s and 423 ms respectively. These results cover many-rule
searches that return every matching rule.

[See all four phases and Java 21 results](https://la3lma.github.io/rmatch-performance-measurements/#jdk-rc2)
· [Read or run the benchmark](https://github.com/la3lma/rmatch-benchmarks/tree/main/tools/jdk)

**Why *Wuthering Heights*?** We picked it more or less at random when
the project began. It was a reasonably large text, and keeping it gives us
a familiar input for comparing changes over time. We took 10,000 words
from its sorted ASCII word list and searched the book itself.

For literal word lists, Aho–Corasick is another option. The Gitleaks
example shows how rmatch handles a collection of regular expressions.
On Java 21, rmatch was **1,176× faster** than the JDK loop on Apple and
**1,000× faster** on AMD for repeat scans with 10,000 words.

In the broader dictionary comparison, rmatch had the shortest repeated-scan
time on both machines. Including setup and twelve scans, Vectorscan finished
sooner on Apple and Hyperscan finished sooner on AMD. Repeating the same book
can favor caching and JVM optimization. A stream of new articles may behave
differently.
[See the timing breakdown](https://la3lma.github.io/rmatch-performance-measurements/story.html).

<details>
<summary>More results for batch matching and match positions</summary>

**Batch matching**

With `AsciiRuleSet.matchingPairs` on Java 27, median throughput on scans 4–12 was
**429 MB/s on Apple M2 Max** and **717 MB/s on AMD Ryzen 9 9950X3D**.
Vectorscan on Apple and Hyperscan on AMD finished the first scan sooner.
[Compare first scans, warm scans and setup costs](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks).

**Match positions**

On both machines, pure Java rmatch 3.0.0-RC2 had a lower median repeated-scan
time than RE2/J 1.8 on all 18 workloads that report match positions.
On AMD the speedup ranged from 1.04× to 95× across those workloads.
The comparison uses scans 4–12 and excludes setup, file I/O and process startup.
[See the workloads and results](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#best).

**Optional native acceleration**

The [source-built JNI SIMD modules](rmatch-jni/README.md) target particular
patterns and input formats. The [experimental selector](rmatch-jni/selector/README.md)
is available on `main` after RC2. The published benchmarks used explicit
factories, with both dictionary searches running in pure Java.

</details>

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

For a quick trial without a build tool, [try RC2 in JShell](#try-rc2-in-jshell).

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
