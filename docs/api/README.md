# Runnable Quickstart: Span Matching vs. ASCII Record Rules

This guide provides two self-contained, runnable Java programs comparing the
two pure-Java APIs in [3.0.0-RC2](../release-notes-3.0.0-RC2.md)
(`no.rmz:rmatch:3.0.0-RC2` on Java 21 or newer). Stable `2.0.0` and
[3.0.0-RC1](../release-notes-3.0.0-RC1.md) support the span matcher;
`AsciiRuleSet` and expanded bracket/escape syntax require RC2.

| You need | Use | Result |
|---|---|---|
| Locations or matched text | `Matcher.match(Buffer)` | A callback per action for the longest nonempty span at each start |
| The IDs found in one ASCII record | `AsciiRuleSet.matchingRules(String)` | A new mutable `BitSet` you can keep |
| IDs for the current record in a loop | `matchingRulesInto(String, BitSet)` | Replaces the contents of a caller-owned set |
| IDs across many ASCII records | `matchingPairs(String[])` | An immutable list of `RuleHit(recordIndex, ruleId)` in record and rule order |

See the [full API reference](reference.md) for all parameters, worker counts, input buffers and optional accelerators.

## Report every matching start

Save this as `Spans.java`. An action can capture a rule ID if several
expressions share the same output collection.

```java
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import no.rmz.rmatch.RMatch;

public class Spans {
  public static void main(String[] args) throws Exception {
    var hits = new ArrayList<String>();
    try (var matcher = RMatch.newSingleMatcher()) {
      matcher.add("a+", (buffer, start, end) ->
          hits.add(start + "-" + end + " " + buffer.getString(start, end)));
      matcher.match(RMatch.stringBuffer("aaa"));
    }
    Collections.sort(hits);
    if (!hits.equals(List.of("0-3 aaa", "1-3 aa", "2-3 a"))) {
      throw new AssertionError(hits);
    }
    System.out.println(hits);
  }
}
```

Positions count UTF-16 code units. The end is exclusive. A second rule such
as `a` would report its own matches, including at the same starts. Register
all rules before the first scan. That scan freezes registration even on
empty input. Reuse the matcher for successive inputs and close it when done.

`newSingleMatcher()` calls actions on the caller's thread. The example uses
that guarantee for its list. With `newMatcher()` or `newMatcher(n)`, workers
can call actions concurrently. Partitioning divides the rules among workers
that read the same buffer. Use thread-safe actions and sort if order matters.
Serialize calls to the matcher itself. Avoid calling back into it from an action.

The `RMatch.stringBuffer` overloads materialize the entire input. Supply a
charset when decoding a path or stream. Close readers and streams you supply.
A custom `Buffer` must support stable concurrent reads, including lookback
and any earlier text requested by callbacks.

## Find rule IDs without retaining spans

Save as `Records.java`. A rule ID is its original zero-based list position.
Repeated matches within a record set the same bit. Duplicate expressions
retain their separate IDs.

```java
import java.util.BitSet;
import java.util.List;
import no.rmz.rmatch.AsciiRuleSet;

public class Records {
  public static void main(String[] args) throws Exception {
    var patterns = List.of("(?i:error)", "code=[0-9]+", "code=[0-9]+");
    String[] records = {"ERROR code=42", "OK", "code=7 code=8"};
    try (var rules = AsciiRuleSet.compile(patterns)) {
      BitSet saved = rules.matchingRules(records[0]);
      BitSet current = new BitSet();
      rules.matchingRulesInto(records[2], current);
      if (!current.equals(BitSet.valueOf(new long[] {6}))) {
        throw new AssertionError(current);
      }
      rules.matchingRulesInto(records[1], current);
      if (!current.isEmpty() || saved.cardinality() != 3) {
        throw new AssertionError("Unexpected record result");
      }
      for (var hit : rules.matchingPairs(records)) {
        System.out.println(hit.recordIndex() + " " + hit.ruleId());
      }
    }
  }
}
```

The five output pairs are `0 0`, `0 1`, `0 2`, `2 1` and `2 2`. The second
record contributes no pair. Use a reusable set when you can finish with the
current answer before the next call. A successful miss clears every bit.
Invalid input leaves the destination unchanged. Clone it before reuse if
you need to retain that answer. Avoid concurrent access to the destination.

Supply one complete ASCII record per string. Line feeds and non-ASCII input
are rejected. A carriage return is data. The rule set serializes scans and
holds the lock for a whole batch. Keep batches bounded, leave the input
array unchanged during a call and close the rule set when finished.

`compile` fails on unsupported rules. To allow partial coverage explicitly,
call `compileSupported` and inspect `disabledRules()` before using the results.
Translation failures retain their original IDs and diagnostics. An error
registering a translated rule still fails the entire compilation. The
[record grammar](../regex-syntax-and-semantics.md#ascii-record-presence)
supports constructs such as scoped flags that the span matcher rejects.
It does not provide captures or offsets.

## Run both examples

From the repository root with the two files saved there, build the
candidate and run the examples on Java 21 or newer.

```sh
./mvnw -q -pl rmatch -am -DskipTests package
jar=rmatch/target/rmatch-3.0.0-RC2.jar
java --class-path "$jar" Spans.java
java --class-path "$jar" Records.java
```

## Compare the cost of each approach

The [3.0.0-RC2 18-workload report](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#best)
covers span reporting across Apple M2 Max and AMD Ryzen 9 9950X3D. The
[RC2 Gitleaks section](https://la3lma.github.io/rmatch-performance-measurements/rc2.html#gitleaks)
(and expanded [record API study](https://la3lma.github.io/rmatch-performance-measurements/gitleaks.html))
compares the three `AsciiRuleSet` methods on 221 unchanged Gitleaks rules across
239,738 lines of Rust source. Check registration, first scan, and warm reuse
separately. The [benchmark source](https://github.com/la3lma/rmatch-benchmarks)
is open for review and pull requests. [JNI](../../rmatch-jni/README.md)
(including the post-RC2 [`AcceleratedRMatch` selector](../../rmatch-jni/selector/README.md))
and [Vector API](../../rmatch-vector/README.md) modules require separate source
builds and explicit opt-in; the examples above use the core Maven Central Java
artifact alone.
