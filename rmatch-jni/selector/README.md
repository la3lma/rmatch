# Experimental JNI matcher selection

`AcceleratedRMatch` chooses one single-worker matcher for a **complete list of
patterns**. You choose how to supply the text. The selector can recommend a
specialized factory or fall back to pure Java. It never times competing
matchers or replays your callbacks to make that decision.

Use the **current source tree** for this add-on. It was added after
3.0.0-RC2 and is separate from the Maven Central JAR. Only calls to
`AcceleratedRMatch` opt in. The [ordinary Java APIs](../../README.md#choose-an-api)
and [manual JNI factories](../README.md#choose-a-factory) keep their behavior.

> **The published [benchmark results](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
> do not use this selector.** The [benchmark runner](https://github.com/la3lma/rmatch-benchmarks/blob/739bb347eec81ef882422410083bbdc489bb8704/tools/occasional/simd/sweep.py#L16-L25)
> chooses each JNI factory explicitly. Both dictionary searches run in Java.
> Selection can increase setup time and slow early scans, even when it
> chooses the same factory. For fixed workloads, compare with a direct call.

For string input, keep `rules` and their corresponding `actions` in the
same order. Create the plan once, then search each document with the
compiled matcher.

```java
var plan = AcceleratedRMatch.forStrings(rules);
System.out.println(plan.explain());
try (var matcher = plan.compile(actions::get)) {
    matcher.match(RMatch.stringBuffer(text));
}
```

[Build the module](#build-and-test) or [run all three examples](#run-all-three-examples).

## Choose the input you already have

| Your input | Create the plan | Pass to `matcher.match(...)` |
| --- | --- | --- |
| Java strings, including a stream of different documents | `AcceleratedRMatch.forStrings(rules)` | `RMatch.stringBuffer(text)` |
| ASCII or Latin-1 bytes, one character per byte | `AcceleratedRMatch.forLatin1(rules)` | `plan.wrapLatin1(bytes)` for stable storage or `plan.copyLatin1(bytes)` for a snapshot |
| The same long string searched repeatedly | `AcceleratedRMatch.forRepeatedStrings(rules)` | Call `plan.prepare(text)` once and reuse the returned view |

The byte methods require a Latin-1 plan. Keep borrowed arrays unchanged
while any reader or callback retains the view. Decode multibyte UTF-8 first
if you want Unicode matching. Byte offsets count bytes. String offsets
count UTF-16 code units.

Only the repeated-string plan accepts `prepare`. For an eligible triple,
case family or whitespace gap it can retain a projection costing one extra
byte per UTF-16 unit. A gap is prepared immediately. A literal projection
is built on first eligible use. For other rules or shorter strings,
`prepare` returns an ordinary string buffer. Reusing rules on many different
documents still requires preparing each new document.

## Build and test

Start at the repository root with `JAVA_HOME` set to a full JDK 21 or
newer. Use a C11 compiler and a native shell on Apple Silicon or x86-64 Linux.

```sh
./mvnw -pl rmatch -am -DskipTests package
export RMATCH_JAR="$PWD/rmatch/target/rmatch-3.0.0-RC2.jar"
cd rmatch-jni/selector
sh build.sh
sh test.sh
```

[build.sh](build.sh) builds the seven JNI modules and their native libraries,
then writes `build/rmatch-jni-selector.jar`. [test.sh](test.sh) runs
[SelectionTest](test/SelectionTest.java) against the ordinary matcher and
checks native entry, rule IDs, spans, input ownership and callback failures.
No shared libraries are installed.

## Run all three examples

Save this as `SelectorDemo.java` in `rmatch-jni/selector/`. The demo uses
the same log rules on strings and bytes, then searches a prepared document
twice. Each call to `compile` creates a new matcher.

```java
import java.nio.charset.StandardCharsets;
import java.util.List;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.selector.AcceleratedRMatch;

public class SelectorDemo {
    static Action report(int id) {
        return (buffer, start, end) -> System.out.printf(
            "%d [%d,%d) %s%n", id, start, end, buffer.getString(start, end));
    }

    public static void main(String[] args) throws Exception {
        var rules = List.of("WARN", "INFO", "ERROR", "DEBUG");
        var strings = AcceleratedRMatch.forStrings(rules);
        System.out.println(strings.explain());
        try (var matcher = strings.compile(SelectorDemo::report)) {
            matcher.match(RMatch.stringBuffer(".".repeat(16384) + "WARN"));
        }

        var bytes = AcceleratedRMatch.forLatin1(rules);
        byte[] packet = "INFO".getBytes(StandardCharsets.ISO_8859_1);
        try (var matcher = bytes.compile(SelectorDemo::report)) {
            matcher.match(bytes.wrapLatin1(packet));
        }

        var repeated = AcceleratedRMatch.forRepeatedStrings(List.of("cat"));
        var input = repeated.prepare(".".repeat(16384) + "cat");
        try (var matcher = repeated.compile(SelectorDemo::report)) {
            matcher.match(input);
            matcher.match(input);
        }
    }
}
```

From the same directory and shell, put the core, the seven factory JARs
and the selector on the module path. The demo uses native code only from
the events, bytes and prepared modules.

```sh
rm_jars="$RMATCH_JAR:build/rmatch-jni-selector.jar"
for mod in bytes events filters prepared triples tuples wide; do
  for file in "../$mod"/build/*.jar; do rm_jars="$rm_jars:$file"; done
done
rm_native=no.rmz.rmatch.jni.events,no.rmz.rmatch.jni.bytes,no.rmz.rmatch.jni.prepared
rm_dirs=../events/build:../bytes/build:../prepared/build

"$JAVA_HOME/bin/javac" --module-path "$rm_jars" \
  --add-modules no.rmz.rmatch.jni.selector -d build/demo SelectorDemo.java
"$JAVA_HOME/bin/java" --module-path "$rm_jars" \
  --add-modules no.rmz.rmatch.jni.selector --enable-native-access="$rm_native" \
  -Djava.library.path="$rm_dirs" -cp build/demo SelectorDemo
```

After the explanation, expect these four lines. The repeated hit comes from
two explicit calls to `match`.

```text
0 [16384,16388) WARN
1 [0,4) INFO
0 [16384,16387) cat
0 [16384,16387) cat
```

## How the choice works

The plan snapshots the expressions in list order. `compile(actions)` calls
the supplied function with each zero-based index to obtain its `Action`.
The ordinary [registration and callback rules](../../docs/api/reference.md#register-patterns-and-handle-matches)
apply. Use inline prefixes for flags. Syntax errors reach the caller as
`RegexpParserException` during compilation. For a changed pattern list,
create a new plan. The returned matcher is the factory’s own single-worker
matcher. Register before searching, use one caller at a time and close
it after use. Callback order is unspecified.

Keep the default `fastpath` engine setting fixed through compilation and
use. Empty lists, lists over 1,024 rules, other engine settings and rule
sets without a suitable specialization choose `java`. Selection considers
the whole list in the following order. The first candidate wins. When
only one byte field scanner could fit, the selector can leave the full
grammar check to that factory during registration. The matcher still checks the actual input on every scan.

| Input | Factory preference |
| --- | --- |
| Strings | Single ASCII triple, whitespace gap or wide literal. Then a complete ASCII case family, literal keys, identifiers, keywords, structural patterns, numeric tuple with fields, and general supported fields. |
| Repeated strings | Same order, preferring prepared matchers for triples, case families and whitespace gaps. |
| Latin-1 bytes | Literal keys, fields with a fixed numeric tuple, delimited runs, then anchored fields. |

For example, a complete case family takes precedence over a keyword set.
When 16 ordinary keys qualify as both literals and keywords, the selector
prefers `LiteralSets` because it can accelerate compact strings too.
See [the factory guide](../README.md#what-if-two-factories-fit) for a worked example.

## Verify the choice and measure the job

- `route()` identifies the chosen factory or `java`. `explain()` describes
  the choice and its input requirements. Both describe the initial rules.
  Neither reads the document or confirms that a scan entered JNI.
- Each matcher checks the actual input on every scan. String paths require
  at least 16,384 UTF-16 units. Some also sample the text for a unit above
  U+00FF. Byte paths require at least four bytes in the matching view.
  The same matcher can enter JNI on one document and use Java on the next.
- In an isolated test, compare the selected factory’s `nativeScans()` before
  and after scanning. An increase confirms entry into JNI. Some paths can
  finish in Java. [Check the counters and spans](../README.md#check-what-actually-ran)
  before comparing speed.
- Compare against `RMatch.newSingleMatcher()` and the corresponding manual
  factory. Measure selection, registration, input preparation and first scan
  separately from repeated scans. Include native loading and the actual
  number of documents and reuses in the job total. For a fixed workload
  you can select a manual factory directly.

## Deploy only where needed

A named application module declares `requires no.rmz.rmatch.jni.selector;`.
All seven [factory modules](../README.md#build-the-selected-module) must
be present for the selector to resolve. The selector itself contains no
native code. Provide matching native libraries and native access for every
factory your rule sets can select. The demo’s limited list covers its
three examples. [test.sh](test.sh) shows the paths for all factories.

Keep JARs and libraries from the same build in application-controlled
directories. A missing library or incompatible symbol can cause a linkage
error during preparation or scanning. Use the ordinary Java API when native
deployment is unavailable.
