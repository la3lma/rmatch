# rmatch

[![Maven Central](https://img.shields.io/maven-central/v/no.rmz/rmatch.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/no.rmz/rmatch)
[![Javadocs](https://javadoc.io/badge2/no.rmz/rmatch/javadoc.svg)](https://javadoc.io/doc/no.rmz/rmatch)
[![Main Gate](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml/badge.svg?branch=main)](https://github.com/la3lma/rmatch/actions/workflows/main-gate.yml)

**Search for many regular expressions at once in Java.** Give each pattern
an action, then reuse the matcher across documents. When two rules match
the same part of the text, you get both results.

[Try it in JShell](#try-rc2-in-jshell) · [Maven or Gradle](#use-from-maven-central) ·
[API guide](#choose-an-api) · [Benchmarks](#why-use-rmatch)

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
order. The second prints only `alert: WARN 404`. Each action receives the
original input and the start and end offsets of its own match.

**Java 21+** · Pure Java · No third-party runtime dependencies ·
[Stable 2.0.0](https://central.sonatype.com/artifact/no.rmz/rmatch/2.0.0) ·
[Try 3.0.0-RC2](https://central.sonatype.com/artifact/no.rmz/rmatch/3.0.0-RC2)

## When to choose rmatch

- **You like the API.** Even with a few patterns, it’s handy to keep each
  rule next to the code that handles it. It’s fast, too. Pure Java rmatch
  beat RE2/J 1.8 on repeated scans in [all 18 RC2 workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#best)
  on both Apple and AMD with Java 21 and 27.
- **You need overlapping matches.** For each pattern, rmatch reports the
  longest nonempty match at every start. Search `aaa` for `a+` and you get
  `aaa`, `aa` and `a`.
- **You have thousands of patterns.** Register them once and let them share
  a scan. On an AMD Ryzen 9 9950X3D, [10,000 dictionary entries](#how-much-does-reuse-matter)
  took 3.84 ms per repeat scan of *Wuthering Heights* in pure Java.
- **You just need to know which rules fired.** The [ASCII record API](#detecting-rules-in-ascii-records)
  returns rule IDs for a line or a batch, even when a rule matches thousands
  of times in the same record.

For one pattern in a short string, `java.util.regex` may be simpler.
Check the [supported syntax](#supported-syntax) before porting a rule set.
If you need captures, backreferences or lookaround, choose another matcher.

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

You should see `find me`. Try the two-rule example [at the top](#rmatch)
in the same session, or type `/exit` to quit.

**Did it work on your machine?** [Tell us how it went](https://github.com/la3lma/rmatch/issues/new).
Your JDK, operating system and a quick “it worked” are useful. If you got
stuck, we’d love to know where.

## Use from Maven Central

All examples here use **3.0.0-RC2** on JDK 21 or newer. For the stable
release, choose `2.0.0` instead. It supports the basic span example.
`AsciiRuleSet` and the [new syntax](docs/release-notes-3.0.0-RC2.md) require RC2.

Add this dependency to a Maven project.

```xml
<dependency>
  <groupId>no.rmz</groupId>
  <artifactId>rmatch</artifactId>
  <version>3.0.0-RC2</version>
</dependency>
```

For Gradle with the Kotlin DSL, use Maven Central and the same coordinates.

```kotlin
repositories { mavenCentral() }
dependencies { implementation("no.rmz:rmatch:3.0.0-RC2") }
```

If you use Java modules, add `requires no.rmz.rmatch;` to `module-info.java`.
The JAR exports one package, `no.rmz.rmatch`. Download the
[RC2 Javadoc JAR](https://repo.maven.apache.org/maven2/no/rmz/rmatch/3.0.0-RC2/rmatch-3.0.0-RC2-javadoc.jar)
or [browse the tagged sources](https://github.com/la3lma/rmatch/tree/rmatch-3.0.0-RC2/rmatch/src/main/java/no/rmz/rmatch).

## Why Use rmatch?

The more often you reuse a rule set, the less its setup cost matters.
If your process exits after one search, measure the whole job. Here’s
[one book where that changes the winner](https://la3lma.github.io/rmatch-performance-measurements/story.html).

### How much does reuse matter?

We searched *Wuthering Heights* for 10,000 literal words from the book.
Each engine reported the same 164,429 matches using one worker.

| Machine | Engine | Time per repeat scan | Total time for setup and 12 scans |
| --- | --- | ---: | ---: |
| Apple M2 Max | rmatch RC2, pure Java 27 | **5.10 ms** | 191.1 ms |
| Apple M2 Max | Vectorscan 5.4.14 | 5.39 ms | **162.6 ms** |
| AMD Ryzen 9 9950X3D | rmatch RC2, pure Java 27 | **3.84 ms** | 150.8 ms |
| AMD Ryzen 9 9950X3D | Hyperscan 5.4.2 AVX2 | 4.16 ms | **110.1 ms** |

Compare the two rows for the same machine. **Bold** marks the faster
engine in each column.

- **Time per repeat scan** measures one pass over the book after the first
  three scans. We use the median of scans 4–12. Pure Java rmatch had a
  median advantage of about 0.3 ms per scan on both machines.
- **Total time** includes preparing all 10,000 patterns once and scanning
  the book twelve times, including the first three scans. Vectorscan
  finished the job 28.5 ms sooner on Apple. Hyperscan finished 40.7 ms
  sooner on AMD.

The table shows medians over four paired runs. Both timings exclude process
startup and file I/O. [Read the experiment](https://la3lma.github.io/rmatch-performance-measurements/story.html).

### How does it compare on other inputs?

The [18 workloads](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
include log fields, source code, books and Chinese subtitles. We compared
median times for scans 4–12 with one worker. The RE2/J adapter runs one
matcher per pattern. These counts held on both Java 21 and 27.

| Lower median scan time | Apple M2 Max | AMD Ryzen 9 9950X3D |
| --- | ---: | ---: |
| Pure Java rmatch vs RE2/J 1.8 | 18 of 18 | 18 of 18 |
| Pure Java rmatch vs every engine tested | 2 of 18 | 2 of 18 |
| rmatch with optional JNI vs every engine tested | 16 of 18 | 15 of 18 |

The two pure Java wins were the 1,000 and 10,000 word dictionaries.
Both still ran in Java with the [JNI add-ons](rmatch-jni/README.md)
installed. The RC2 runner selects factories explicitly for each workload.
The Maven JAR alone gives you the pure Java results.

These rankings describe the tested inputs and machines. If you know a
faster way to get the same matches, [review the comparison](https://la3lma.github.io/rmatch-performance-measurements/story.html#review)
or [send a benchmark pull request](https://github.com/la3lma/rmatch-benchmarks).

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

## Choose an API

[Complete Java example](#copy-paste-example) · [Worker count](#choose-the-worker-count) ·
[Patterns and callbacks](#register-patterns-and-handle-matches) ·
[Inputs and streams](#buffer-inputs-and-streams) · [ASCII records](#detecting-rules-in-ascii-records) ·
[Regex syntax](#supported-syntax) · [Optional accelerators](#optional-accelerators) ·
[Feedback](#questions-bugs-and-feedback) · [Upgrading](docs/release-notes-3.0.0-RC2.md)

Suppose the text is `aaa` and rule 0 is `a+`. Do you need all three
overlapping matches, or just the fact that rule 0 matched?

| What you want | Call | Result for this input |
| --- | --- | --- |
| Text, positions or a count of occurrences | [`Matcher.match(buffer)`](#copy-paste-example) | Three callbacks for `aaa`, `aa`, `a` in unspecified order |
| The rules that matched one ASCII record | [`matchingRules(record)`](#detecting-rules-in-ascii-records) | A new `BitSet` containing `{0}` |
| Just the current record’s answer in a loop | [`matchingRulesInto(record, destination)`](#detecting-rules-in-ascii-records) | Your `BitSet` now contains `{0}` |
| Rule IDs across a batch of ASCII records | [`matchingPairs(records)`](#detecting-rules-in-ascii-records) | For an array containing only `"aaa"`, one pair `(0, 0)` |

Use the span matcher for Unicode text or matches that can cross lines.
Use the record API when each input stands alone and one hit per rule is
enough. Both APIs let you register patterns once and reuse them.

## Copy-Paste Example

Save this as `Example.java`. It registers two rules, then searches each
input with the same matcher. Each action identifies its own rule.

```java
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;

public class Example {
  public static void main(String[] args) throws Exception {
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add("ERROR|WARN", (buffer, start, end) ->
          System.out.println("level " + buffer.getString(start, end)));
      matcher.add("user:[a-z]+", (buffer, start, end) ->
          System.out.println("user " + buffer.getString(start + 5, end)));

      matcher.match(RMatch.stringBuffer("INFO user:alice WARN disk nearly full"));
      matcher.match(RMatch.stringBuffer("ERROR disk full"));
    }
  }
}
```

With the [downloaded JAR](#try-rc2-in-jshell) in the same directory, run
`java --class-path rmatch-3.0.0-RC2.jar Example.java`. The first scan
prints `user alice` and `level WARN` in either order. The second prints
`level ERROR`. The user action skips the five characters of the literal
prefix `user:` to extract the name.

<details>
<summary>Starting a Maven project from scratch</summary>

Put `Example.java` in `src/main/java/` and save this as `pom.xml` at the
project root. The example was tested with Maven 3.9.11 and JDK 21.

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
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
      <version>3.0.0-RC2</version>
    </dependency>
  </dependencies>
</project>
```

From the project root run `mvn -q compile exec:java -Dexec.mainClass=Example`.

</details>

Paste each of the following core examples into a fresh
[JShell session](#try-rc2-in-jshell) with the RC2 JAR.

## Choose the worker count

All three `RMatch` factories return a new `Matcher` with the same match
selection rules. They differ in where the work and callbacks run.

| Factory | When to choose it | Execution |
| --- | --- | --- |
| `RMatch.newSingleMatcher()` | Start here for small inputs, an ordinary `ArrayList` of hits, or an application that already parallelizes over documents. | The caller runs the scan and every action. No worker pool. |
| `RMatch.newMatcher()` | Try this for a large rule set when callbacks are thread-safe. | RC2 uses one partition for up to two available processors. Otherwise it uses 1.5 times the JVM’s available processor count, rounded down and capped at 1,024. This default can change. |
| `RMatch.newMatcher(int parallelism)` | Limit workers in a shared service or compare worker counts on your actual inputs. | Choose 1–1,024 pattern partitions. This also caps concurrent workers. `1` equals `newSingleMatcher()`. Values outside the range throw `IllegalArgumentException`. |

Each partition searches **the same input** with its own subset of patterns.
Extra workers cost memory and can compete for memory bandwidth. Try one
worker first, then measure before increasing the count.

Here two rules share a thread-safe counter. If you only need a count, the
action can skip extracting the matched text.

```java
import no.rmz.rmatch.Action;
import no.rmz.rmatch.RMatch;
import java.util.concurrent.atomic.LongAdder;

var count = new LongAdder();
Action increment = (buffer, start, end) -> count.increment();
try (var matcher = RMatch.newMatcher(2)) {
    matcher.add("WARN", increment);
    matcher.add("ERROR", increment);
    matcher.match(RMatch.stringBuffer("WARN ERROR WARN"));
}
System.out.println(count.sum());  // 3
```

## Register patterns and handle matches

| Call | Parameters and behavior |
| --- | --- |
| `add(String pattern, Action action)` | Register a regular expression in the [span syntax](#supported-syntax) and the code to run for each match. Matching is case-sensitive by default. |
| `add(String pattern, Set<PatternFlag> flags, Action action)` | Use per-rule options when the expression and configuration come from different places. An empty set or `null` adds no flags. |
| `match(Buffer input)` | Search one [buffer](#buffer-inputs-and-streams) with every registered rule. Results go to actions. A miss makes no calls. |
| `close()` | Release the matcher and its workers. Use try-with-resources because worker threads can keep the JVM alive. Repeated closes are safe. |

The first `match` freezes registration, even if the input is empty or
the scan fails. Build another matcher to change the rules. Adding a rule
after that first scan or using a closed matcher throws `IllegalStateException`.
A null pattern, action or input throws `NullPointerException`.

### Knowing which pattern matched

An `Action` implements `void performMatch(Buffer buffer, long start, long end)`.
It gets the original buffer and the whole match. `start` is inclusive and
`end` exclusive, both in zero-based UTF-16 code units. Use `end - start`
for the length and `buffer.getString(start, end)` for the text. A character
outside the basic multilingual plane occupies two units.

Capture a rule ID in each action if you want positions **and** rule IDs.
Here the first rule ignores case, while the second matches lowercase only.

```java
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.PatternFlag;
import java.util.*;

var patterns = List.of("a+", "a");
var hits = new ArrayList<String>();
try (var matcher = RMatch.newSingleMatcher()) {
    for (int i = 0; i < patterns.size(); i++) {
        int id = i;
        Set<PatternFlag> flags = id == 0 ? Set.of(PatternFlag.CASE_INSENSITIVE) : Set.of();
        matcher.add(patterns.get(id), flags, (buffer, start, end) ->
            hits.add(id + " [" + start + "," + end + ") " + buffer.getString(start, end)));
    }
    matcher.match(RMatch.stringBuffer("Aa"));
}
Collections.sort(hits);
hits.forEach(System.out::println);
```

```text
0 [0,2) Aa
0 [1,2) a
1 [1,2) a
```

Rule 0 reports its longest nonempty match at **each** start. Rule 1
reports its own match at start 1. No ordering is guaranteed, even on one
thread. Sort by numeric offsets if you need document order. A partitioned
matcher needs a thread-safe collector when several actions write to it.

RC2 has one programmatic option, `PatternFlag.CASE_INSENSITIVE`. It adds
the prefix `(?i)` using Java’s single-`char` case mappings. This does not
perform locale-specific or multi-character folding. Use either the flag
with a bare pattern or a single inline prefix such as `(?is)`. Stacking
prefixes is invalid. For configuration files, `PatternFlag.values()` lists
the options and `PatternFlag.valueOf("CASE_INSENSITIVE")` resolves the
exact enum name.

Registering the same action object twice for the same resulting expression
has no additional effect. For example, `"cat"` with the flag and `"(?i)cat"`
are the same registration for that action. Distinct action objects each
receive their own callbacks, even if they compare equal.

### Handle errors and concurrent calls

`RegexpParserException` is a checked exception. Catch it at registration
to identify a bad expression before scanning. You can still register a
valid rule after a parse error.

```java
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

try (var matcher = RMatch.newSingleMatcher()) {
    String pattern = "[";
    try {
        matcher.add(pattern, (b, start, end) -> {});
    } catch (RegexpParserException ex) {
        System.out.println("Rejected " + pattern + " because " + ex.getMessage());
    }
}
```

Most applications only catch this exception. Code adapting another parser
can construct `RegexpParserException(String message)` for a diagnostic or
`RegexpParserException(Exception cause)` to preserve the original failure.

Use one caller per matcher at a time. Avoid calling into the same matcher
from an action. If an action throws, its partition stops. Other partitions
finish before the first recorded failure reaches the caller. Results already
delivered remain visible. You can reuse the matcher after an action failure.

Interruption while waiting for workers is different. `match` restores the
interrupt flag and throws `IllegalStateException`. Workers may still read
the input and invoke actions, so keep their data available. An interrupted
`close` also preserves the interrupt flag.

## Buffer Inputs and Streams

Each `RMatch.stringBuffer(...)` overload returns a `Buffer` backed by a
complete Java string. Choose the overload that fits the data you have.

| Input parameters | When to use it |
| --- | --- |
| `String text` | The text is already in memory. Reuse the buffer to scan it with several matchers. |
| `CharSequence text` | You have a `StringBuilder` or another sequence. RC2 takes a snapshot with `toString()` at the call. |
| `Path path, Charset charset` | Read an entire file using its known encoding. Invalid byte sequences cause an `IOException`. |
| `Reader reader` | The source already provides decoded characters. RC2 reads from the current position to EOF. |
| `InputStream stream, Charset charset` | Read the remaining bytes to EOF and decode them. This overload replaces malformed or unmappable sequences. For strict decoding use a reader configured to report errors. |

The last three calls can throw `IOException`. Close readers and streams
you supply. Allow memory for the full decoded input and any temporary
copies. Use finite inputs.

Here are five ways to obtain a buffer. For the file examples, start JShell
in a directory containing a UTF-8 file named `app.log`.

```java
import no.rmz.rmatch.RMatch;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

var text = RMatch.stringBuffer("WARN");
var snapshot = RMatch.stringBuffer(new StringBuilder("WARN"));
var path = Path.of("app.log");
var file = RMatch.stringBuffer(path, UTF_8);
try (var reader = Files.newBufferedReader(path, UTF_8)) {
    var characters = RMatch.stringBuffer(reader);
}
try (var stream = Files.newInputStream(path)) {
    var bytes = RMatch.stringBuffer(stream, UTF_8);
}
```

### Implement a custom buffer

For existing, stable character storage, implement `Buffer` and pass it to
`match`. Here a small read-only view borrows an array.

```java
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.RMatch;

record CharView(char[] data) implements Buffer {
    public boolean hasCharAt(long pos) { return pos >= 0 && pos < data.length; }
    public char charAt(long pos) { return data[Math.toIntExact(pos)]; }
}
try (var matcher = RMatch.newSingleMatcher()) {
    matcher.add("cat", (b, start, end) -> System.out.println(b.getString(start, end)));
    matcher.match(new CharView("a cat".toCharArray()));  // prints cat
}
```

- `boolean hasCharAt(long pos)` tests whether a zero-based position is
  readable. For a nonnegative position, `false` signals end of input.
  Wait for more data if it is only temporarily unavailable.
- `char charAt(long pos)` returns one UTF-16 code unit at a valid position.
- `String getString(long start, long stop)` returns `[start, stop)`.
  The default reads via `charAt`. Override it if you can copy a range
  more efficiently.

Keep the content stable for all readers. Workers read concurrently at
different positions, may look back for context and can revisit input.
Callbacks may request much earlier text. A custom buffer does not guarantee
bounded memory or streaming. RC2 can materialize the input and some search
paths use `int` indices even though the interface uses `long`.

## Detecting rules in ASCII records

Use `AsciiRuleSet` for questions like “which alerts fired on each line?”
Give it a `List<String>` of patterns in rule ID order. IDs start at zero.
Duplicate expressions keep distinct IDs. Ten occurrences of one rule
still count as one hit for that record.

We ran [all 221 Gitleaks v8.30.1 content regexes](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks)
unchanged on 239,738 ASCII lines of Rust source. The Java 27 batch API
scanned 429 MB/s on Apple M2 Max and 717 MB/s on AMD Ryzen 9 9950X3D
on scans 4–12. All engines agreed on the 14 line and rule pairs.
Native engines were faster on the first scan. This test covers regex
presence only and excludes path filters, entropy checks and allowlists.

### Compile the rules

| Call | When to use it |
| --- | --- |
| `AsciiRuleSet.compile(List<String> rules)` | Use by default when every rule matters. An unsupported rule fails the call with `RegexpParserException`. |
| `AsciiRuleSet.compileSupported(List<String> rules)` | Use to assess compatibility or when you explicitly accept partial coverage. Rules that fail translation are disabled. Failure to compile a translated rule still aborts the call. |
| `disabledRules()` | Check this immutable `Map<Integer, String>` of original IDs to rejection reasons before relying on partial results. It is empty if no rules were skipped. |

Both factories read the list during compilation only. An empty list is
valid. Changing the list later has no effect. Compile another set to change
the rules.

### Choose how to receive hits

| Method | Return value and ownership |
| --- | --- |
| `matchingRules(String record)` | A fresh, mutable `BitSet`. Keep or change it independently of future searches. Test rule `i` with `get(i)`. |
| `matchingRulesInto(String record, BitSet destination)` | Returns `void`. Overwrites your set on success, clearing it on a miss. Invalid input leaves it unchanged. The matcher never retains it. Clone it to save the result before the next call. |
| `matchingPairs(String[] records)` | An immutable `List<AsciiRuleSet.RuleHit>`, sorted by record index and then rule ID. Records without hits contribute no pairs. |

This example uses all three methods on the same data. Two occurrences of
`code=` set bit 1 only once. The saved answer survives a later miss.

```java
import no.rmz.rmatch.AsciiRuleSet;
import java.util.BitSet;
import java.util.List;

var patterns = List.of("(?i:error)", "code=[0-9]+");
String[] lines = {"ERROR code=42", "OK", "code=7 code=8"};
try (var rules = AsciiRuleSet.compile(patterns)) {
    BitSet saved = rules.matchingRules(lines[0]);
    BitSet current = new BitSet();
    rules.matchingRulesInto(lines[2], current);
    System.out.println(current);   // {1}
    rules.matchingRulesInto(lines[1], current);
    System.out.println(current);   // {}
    System.out.println(saved);     // {0, 1}
    for (var hit : rules.matchingPairs(lines)) {
        System.out.println(hit.recordIndex() + " " + hit.ruleId());
    }
}
```

The last loop prints `0 0`, `0 1` and `2 1` on separate lines. In the
record `AsciiRuleSet.RuleHit(int recordIndex, int ruleId)`, `recordIndex()`
indexes the original array and `ruleId()` indexes the original list.
Both start at zero. You can construct `new AsciiRuleSet.RuleHit(2, 1)` as
an expected value in a test. Record equality compares both indices.

### Check which rules were skipped

Here rule 1 can match the empty string, so the record compiler rejects it.
The two copies of `"cat"` keep their original IDs.

```java
import no.rmz.rmatch.AsciiRuleSet;
import java.util.List;

try (var rules = AsciiRuleSet.compileSupported(List.of("cat", "a*", "cat"))) {
    rules.disabledRules().forEach((id, why) -> System.out.println(id + " " + why));
    System.out.println(rules.matchingRules("cat"));  // {0, 2}
}
```

### Record boundaries and lifetime

- Supply one complete ASCII string per record. Empty records are valid.
  A carriage return is data. A line feed or a character above U+007F
  throws `IllegalArgumentException`, even with no active rules. A null
  argument or null list or array element throws `NullPointerException`.
- Matches stay within one record. Every successful path must consume
  at least one character. The [record grammar](docs/regex-syntax-and-semantics.md#ascii-record-presence)
  supports scoped ASCII case flags, named groups and lazy quantifiers.
  Results contain rule IDs only. Use the span matcher for offsets or text.
- Searches and `close()` serialize on one instance. A whole batch holds
  that lock. Use bounded batches when sharing a set. Keep the array stable
  and the destination private during a call.
- `close()` releases the matcher and its cache. Repeating it is safe.
  Further scans throw `IllegalStateException`. Saved results and
  `disabledRules()` remain available.

[Compare the three record APIs on 221 Gitleaks rules](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks)
or [run complete Java programs for both APIs](docs/api/README.md).

## Supported Syntax

These rules apply to the **span matcher**. Use the separate
[record grammar](docs/regex-syntax-and-semantics.md#ascii-record-presence)
for `AsciiRuleSet`. The examples below are pattern text. In a Java string,
double each backslash, for example `"code=\\d+"` to match `code=42`.

| To match | Write | Notes |
| --- | --- | --- |
| Exact text or alternatives | `cat`, `cat\|dog` | Adjacent terms concatenate. Alternatives compete for the longest match at each start. |
| A group | `(ab)`, `(?:ab)` | Both group terms without capturing them. |
| The previous atom zero or one, zero or more, or one or more times | `a?`, `a*`, `a+` | Only nonempty spans are reported. |
| Exactly, between, or at least a given number of repetitions | `a{3}`, `a{2,4}`, `a{2,}` | Counted expansion is capped at 1,000. |
| Any single UTF-16 unit | `.` | Includes newline. The prefix `(?s)` has no additional effect. |
| A character in a set, range or complement | `[abc]`, `[a-z]`, `[^abc]` | RC2 adds ASCII POSIX classes such as `[[:alnum:]]`, class unions and complemented members. |
| ASCII digits, word characters or whitespace | `\d`, `\w`, `\s` | Uppercase forms `\D`, `\W`, `\S` match their complements. |
| A literal metacharacter, control character or hex value | `\.`, `\\`, `\n`, `\t`, `\r`, `\f`, `\x41` | RC2 hex escapes take exactly two digits. |
| Line start or end | `^`, `$` | Start of input or after LF, end of input or before LF. Always active. |
| A word boundary or its inverse | `\b`, `\B` | ASCII letters, digits and underscore count as word characters. |
| A pattern ignoring case | `(?i)cat` | Equivalent to passing `Set.of(PatternFlag.CASE_INSENSITIVE)` with `"cat"`. |

## Important Limitations

The span matcher does not support captures, backreferences, lookaround,
lazy or possessive quantifiers, Unicode property classes, scoped or
mid-pattern flags, or a mode where dot excludes newlines. Pair assertions
with consuming text. A purely zero-width pattern such as `^$` is outside
the reporting contract.

See the [complete grammar and match selection rules](docs/regex-syntax-and-semantics.md)
for escaping, class names, limits and differences from `java.util.regex`.

## Optional accelerators

The Maven JAR contains the two pure Java APIs above. These separate
source builds require an explicit factory call. Installing one leaves
`RMatch` and `AsciiRuleSet` unchanged. Include preparation, native loading
and startup when comparing them with the ordinary matcher.

<details>
<summary>JNI for particular rule sets and input formats</summary>

Follow the [JNI build and launch instructions](rmatch-jni/README.md).
Use a matching add-on JAR and native library. An eligible scan can fail
with a linkage error if the library is missing. Each factory below has a
`newSingleMatcher()` method with the usual `add`, `match` and `close`
calls. The factory checks the complete set of registered rules and the
input. Ineligible searches fall back to Java.

| Input or search | Factory under `no.rmz.rmatch.jni` |
| --- | --- |
| One three-character ASCII alphanumeric literal | [`NativeMatchers`](rmatch-jni/triples/) |
| One 4–32 unit literal containing a character above U+00FF | [`wide.WideMatchers`](rmatch-jni/wide/) |
| 4–16 literal keys, or fields with a character class between fixed parts | [`events.LiteralSets` or `events.FieldSets`](rmatch-jni/events/) |
| An ASCII whitespace gap or all case spellings of one word | [`filters.FilterMatchers`](rmatch-jni/filters/) |
| Repeated searches on the same string | [`prepared.PreparedLiteralMatchers`](rmatch-jni/prepared/) for triples or case spellings, [`filters.PreparedGapMatchers`](rmatch-jni/filters/) for gaps |
| Delimited identifiers, 128–1,024 literal identifiers, or 16–96 short keywords | [`structures.StructureMatchers`, `structures.IdentifierMatchers` or `structures.KeywordMatchers`](rmatch-jni/filters/) respectively |
| Numeric fields with one fixed-format tuple | [`tuples.TupleFields` for strings or `tuples.ByteTupleFields` for bytes](rmatch-jni/tuples/) |
| 4–8 anchored fields on Latin-1 bytes | [`tuples.ByteAnchoredFields`](rmatch-jni/tuples/) |
| 4–16 literal keys on Latin-1 bytes | [`bytes.ByteLiteralSets`](rmatch-jni/bytes/) |

For ordinary strings use `RMatch.stringBuffer(text)`. The two prepared
factories instead pair with their own `prepare(String text)` views. Reuse
the view across scans when the extra byte per UTF-16 unit is worthwhile.

For example, if messages already arrive as Latin-1 bytes, use a byte
factory. This example creates a small packet to illustrate ownership.

```java
import java.nio.charset.StandardCharsets;
import java.util.List;
import no.rmz.rmatch.jni.bytes.ByteLiteralSets;

class Packet {
  public static void main(String[] args) throws Exception {
    byte[] packet = "WARN disk full".getBytes(StandardCharsets.ISO_8859_1);
    try (var matcher = ByteLiteralSets.newSingleMatcher()) {
      for (String key : List.of("WARN", "INFO", "ERROR", "DEBUG")) {
        matcher.add(key, (b, start, end) -> System.out.println(key));
      }
      matcher.match(ByteLiteralSets.wrapLatin1(packet));  // WARN
    }
  }
}
```

- `wrapLatin1(byte[] bytes)` borrows an entire stable array. Keep it
  unchanged until all readers finish. `copyLatin1(byte[] bytes)` takes a
  snapshot for storage you need to reuse. Offsets count bytes. Decode
  UTF-8 separately. `ByteLiteralSets.fromLatin1(String text)` converts a
  string and rejects characters outside Latin-1.
- On the byte factories, `newRegionMatcher()` requests bounded region
  copies. Compare it when GC latency matters. For 5–16 mixed numeric and
  uppercase fields, see [`ByteTupleFields.newRunMatcher()`](rmatch-jni/tuples/#mixed-runs-on-byte-inputs).
- Where available, `supports` checks a literal or list of patterns,
  `supportsGap` checks a gap expression, `supportsCaseFamily` checks a
  list of spellings, and `mayApply` screens a list of rules. Input
  eligibility still matters. Compare `nativeScans()` before and after a
  search to see which path ran. Some factories expose `copyCount()` for
  JVM-reported copies or `allocationFallbacks()` for allocation failures.
  These are shared diagnostics, so isolate other callers when measuring.

</details>

<details>
<summary>Vector API for repeated searches over existing UTF-16 arrays</summary>

[Build the Vector module](rmatch-vector/README.md) and launch with
`--add-modules=jdk.incubator.vector -Drmatch.experimental.vector=true`.
With either option missing the array search uses scalar code.

```java
import no.rmz.rmatch.vector.ArrayBuffers;

class Slice {
  public static void main(String[] args) throws Exception {
    char[] text = ("skip" + " ".repeat(8192) + "cat").toCharArray();
    try (var matcher = ArrayBuffers.newSingleMatcher()) {
      matcher.add("cat", (b, start, end) -> System.out.println(start));
      matcher.match(ArrayBuffers.wrap(text, 4, text.length - 4));  // 8192
    }
  }
}
```

`ArrayBuffers.wrap(char[] text, int offset, int length)` borrows a valid
slice beginning at `offset` for `length` UTF-16 units. Results are relative
to the slice. Keep it unchanged while any reader uses it. The specialized
path needs one unflagged three-character literal of ASCII letters, digits,
spaces or underscores, one action and at least 8,192 units. Prefer the
ordinary matcher if each search would require converting a string.

</details>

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

## Release Notes and Roadmap

The stable API and documented matching semantics follow semantic versioning.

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
  tooling. It is outside the Maven Central release lane.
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
