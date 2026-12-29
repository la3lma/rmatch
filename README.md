# rmatch

[![Maven Central](https://img.shields.io/maven-central/v/no.rmz/rmatch.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/no.rmz/rmatch)
[![Javadocs](https://javadoc.io/badge2/no.rmz/rmatch/javadoc.svg)](https://javadoc.io/doc/no.rmz/rmatch)
[![Main Gate](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml/badge.svg?branch=main)](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml)

**Search for many regular expressions at once in Java.** Give each pattern
an action. Reuse the matcher across log lines, source files or whole books.

Java 21+ · Pure Java · Non-backtracking · No third-party runtime dependencies · [Apache 2.0](LICENSE)

[Try it in JShell](#try-rc2-in-jshell) · [Install](#use-from-maven-central) ·
[API reference](docs/api/reference.md) · [Benchmarks](#how-much-does-reuse-matter)

Take the log message `ERROR 503`. One rule should report the whole alert.
Another should flag the `503` inside it. You can do both in one search.

```java
import no.rmz.rmatch.RMatch;

try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("(WARN|ERROR) [0-9]{3}", (text, start, end) ->
        System.out.println("alert: " + text.getString(start, end)));
    matcher.add("5[0-9]{2}", (text, start, end) ->
        System.out.println("server error: " + text.getString(start, end)));

    matcher.match(RMatch.stringBuffer("ERROR 503"));
    matcher.match(RMatch.stringBuffer("WARN 404"));
}
```

The first search prints `alert: ERROR 503` and `server error: 503` in either
order. The second prints only `alert: WARN 404`.

## When to choose rmatch

- **You like the API.** Even with two rules, it’s handy to keep each pattern
  next to its action. Pure Java rmatch also beat RE2/J 1.8 on repeated scans
  in [all 18 RC2 workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#best)
  on both Apple and AMD with Java 21 and 27.
- **You need overlapping matches.** For each pattern, you get the longest
  nonempty match at every start. Searching `aaa` for `a+` finds `aaa`,
  `aa` and `a`.
- **You reuse a large rule set.** Hundreds or thousands of rules can share
  a scan. You pay the cost of registering them once.
- **You only need rule IDs.** The [ASCII record API](#detecting-rules-in-ascii-records)
  can tell you which rules fired on each line without a callback for every hit.

For one pattern in a short string, `java.util.regex` may be simpler.
Check the [supported syntax](docs/api/reference.md#supported-syntax)
before porting existing rules. rmatch doesn’t support capture groups,
backreferences or lookaround.

## Try RC2 in JShell

[Download the 3.0.0-RC2 JAR](https://repo.maven.apache.org/maven2/no/rmz/rmatch/3.0.0-RC2/rmatch-3.0.0-RC2.jar).
From the download directory, start JShell with JDK 21 or newer.

```sh
jshell --class-path rmatch-3.0.0-RC2.jar
```

Paste the [example above](#rmatch), or start with one rule.

```java
import no.rmz.rmatch.RMatch;
try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("find [a-z]+", (text, start, end) ->
        System.out.println(text.getString(start, end)));
    matcher.match(RMatch.stringBuffer("Can you find me?"));
}
```

You should see `find me`. Type `/exit` to quit.

## Use from Maven Central

These examples use [3.0.0-RC2](https://central.sonatype.com/artifact/no.rmz/rmatch/3.0.0-RC2).
[2.0.0](https://central.sonatype.com/artifact/no.rmz/rmatch/2.0.0) is the latest
stable release. Choose RC2 for the ASCII record API and [expanded syntax](docs/release-notes-3.0.0-RC2.md).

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

For Java modules, add `requires no.rmz.rmatch;` to `module-info.java`.
Here’s a [complete Maven project](docs/api/reference.md#copy-paste-example).

## Choose an API

**Need the text or its position?** Start with `RMatch.newSingleMatcher()`.
Register all rules before the first scan. Each action receives the original
buffer, the start offset and the exclusive end offset. String offsets
count UTF-16 code units. Reuse the matcher and close it when you’re done.

### Detecting rules in ASCII records

**Need to know which rules matched?** Compile a list with
`AsciiRuleSet.compile(rules)`. The first rule has ID 0. Each rule appears
at most once per record.

| What you need | Method |
| --- | --- |
| A new set of IDs you can keep | `matchingRules(record)` |
| To reuse your own `BitSet` in a loop | `matchingRulesInto(record, destination)` |
| All record and rule ID pairs in a batch | `matchingPairs(records)` |

[Run both APIs](docs/api/README.md) · [All parameters and examples](docs/api/reference.md) ·
[Worker count](docs/api/reference.md#choose-the-worker-count) ·
[Buffers and streams](docs/api/reference.md#buffer-inputs-and-streams) ·
[Optional accelerators](docs/api/reference.md#optional-accelerators)

## How much does reuse matter?

We searched *Wuthering Heights* for 10,000 literal words from the book.
Each engine reported the same 164,429 matches. **Java won the repeated
scan. Vectorscan and Hyperscan finished the twelve-scan job sooner.**

| Machine | Engine | Time per repeat scan | Total time for setup and 12 scans |
| --- | --- | ---: | ---: |
| Apple M2 Max | rmatch RC2, pure Java 27 | **5.10 ms** | 191.1 ms |
| Apple M2 Max | Vectorscan 5.4.14 | 5.39 ms | **162.6 ms** |
| AMD Ryzen 9 9950X3D | rmatch RC2, pure Java 27 | **3.84 ms** | 150.8 ms |
| AMD Ryzen 9 9950X3D | Hyperscan 5.4.2 AVX2 | 4.16 ms | **110.1 ms** |

Compare rows on the same machine. **Bold** marks the faster time.
The first timing column measures one pass over the book (median of
scans 4–12). The second includes pattern setup and all twelve scans.
We report medians from four paired runs with one worker, excluding
process startup and file I/O. [How we measured reuse](https://la3lma.github.io/rmatch-performance-measurements/story.html).

### How did the other workloads compare?

The [18 workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
include logs, source code and Chinese subtitles. We compared the median
time for scans 4–12. The RE2/J adapter runs one matcher per pattern.

- **Pure Java** had the lowest time of all tested engines on the two
  dictionary searches, with 1,000 and 10,000 words.
- **With [opt-in JNI matchers](rmatch-jni/README.md)**, rmatch led on 16
  of 18 workloads on Apple and 15 on AMD. Both dictionaries still ran in Java.

**The published benchmarks do not use automatic selection.** The
[runner picks a factory for each workload](https://github.com/la3lma/rmatch-benchmarks/blob/739bb347eec81ef882422410083bbdc489bb8704/tools/occasional/simd/sweep.py#L16-L25).
For convenience, you can separately build the [experimental
`AcceleratedRMatch` selector](rmatch-jni/selector/). It can add setup time
and slow early scans.

[All results and methodology](https://la3lma.github.io/rmatch-performance-measurements/) ·
[Benchmark source](https://github.com/la3lma/rmatch-benchmarks) ·
[221 Gitleaks rules on Rust source](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks)

## Tell us how it went

[Did it work on your machine?](https://github.com/la3lma/rmatch/issues/new)
A quick “it worked” with your JDK and operating system is welcome.
If you got stuck, tell us where. For a surprising match, please include
the smallest pattern and input that reproduce it.

[Release notes](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) ·
[How to run the benchmarks](docs/api/reference.md#developer-performance-workflow)
