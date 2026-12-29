# Opt-in JNI SIMD matchers

Start with [pure Java](../README.md#choose-an-api). `no.rmz:rmatch` on Maven
Central has zero native dependencies, and calling `RMatch.newSingleMatcher()`
always runs pure Java even when every add-on below is on the module path.

When scanning dominates CPU time on a specific hot path, `rmatch-jni` provides
**seven source-built SIMD modules** (ARM64 NEON, x86-64 SSSE3/SSE2, and
AVX-512) specialized for recurring pattern and buffer shapes—literal sets,
anchored log fields, keyword and identifier sets, UTF-16 wide literals, and
Latin-1 byte arrays. Any registration or input outside a factory's envelope
falls back automatically to the pure-Java matcher with identical span
semantics.

> **Manual vs. automatic selection:** Pick a factory directly from the tables
> below for fixed workloads (this is how the
> [published 3.0.0-RC2 benchmarks](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
> achieved **16/18** workload leads on Apple M2 Max and **15/18** on AMD Ryzen
> 9 9950X3D). On `main`, the experimental
> [`AcceleratedRMatch` selector](selector/README.md) can also inspect a full
> pattern list once and route to an eligible JNI factory or pure Java.

## Automatic or manual selection?

- **For convenience**, try the [experimental automatic selector](selector/).
  Give `AcceleratedRMatch` all your rules and tell it whether you have
  strings, Latin-1 bytes or a string you’ll search repeatedly. It chooses
  a factory and explains its choice. You must build it separately and
  call it explicitly.
- **For a known workload**, [choose a factory directly](#choose-a-factory).
  You can deploy just the module you need and avoid the cost of selection.

**The [published benchmarks](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
do not use `AcceleratedRMatch`.** The runner specifies the factory for
each JNI workload. The two dictionary searches use pure Java.

## Choose a factory

1. **What result do you need?** If you only want the rule IDs found in
   each ASCII record, use [`AsciiRuleSet`](../README.md#detecting-rules-in-ascii-records).
   For positions, matched text or counts, continue below.
2. **What input do you already have?** Choose [a Java string](#java-strings),
   [the same string searched repeatedly](#repeated-searches-on-the-same-string)
   or [ASCII or Latin-1 bytes](#ascii-or-latin-1-bytes).
3. **Does the whole rule set fit a row?** One extra rule can cause a
   fallback to Java. For mixed patterns, custom buffers or large dictionaries,
   start with the ordinary matcher. Both *Wuthering Heights* dictionaries
   in the [RC2 results](https://la3lma.github.io/rmatch-performance-measurements/rc2.html)
   ran in Java.

Factory names below are relative to `no.rmz.rmatch.jni`. Call
`newSingleMatcher()` on the chosen class unless another method is shown.
Keep the default fastpath engine. The links give the exact restrictions
and [build instructions](#build-the-selected-module).

### Java strings

Use `RMatch.stringBuffer(text)`. These native paths require at least
**16,384 UTF-16 code units per input**. Shorter strings use Java. Combining
short records to reach the threshold can change which matches you get.

| Complete rule set | Factory | Example |
| --- | --- | --- |
| 4–16 distinct literals of 4–32 ASCII letters, digits or spaces | [`events.LiteralSets`](events/) | `WARN`, `INFO`, `ERROR`, `DEBUG` |
| 4–16 distinct fields with a supported character class between fixed parts | [`events.FieldSets`](events/) | Delimited numeric fields |
| 4–15 numeric fields plus one fixed-format numeric tuple | [`tuples.TupleFields`](tuples/) | Log fields and a timestamp |

The following factories also **sample the input** and stay in pure Java if the
sample contains no UTF-16 unit above `U+00FF` (including every pure ASCII or
Latin-1 `String`). Under JDK Compact Strings, HotSpot stores pure Latin-1
strings at one byte per character where Java's built-in fastpaths avoid UTF-16
JNI overhead; once any character above `U+00FF` inflates the `String` to
two-byte UTF-16 storage, these NEON/AVX-512 UTF-16 kernels avoid that penalty.
Sampling is a speed heuristic only—missing an isolated wide character cannot
change match results.

| Complete rule set | Factory | RC2 workload |
| --- | --- | --- |
| One three-character ASCII alphanumeric literal | [`NativeMatchers`](triples/) | Sherlock dense or miss |
| One literal of 4–32 BMP letters, digits, middle dots or internal ASCII spaces, including a character above U+00FF | [`wide.WideMatchers`](wide/) | Chinese subtitles |
| One whitespace gap such as `foo\s+bar`, or every case spelling of one 3–6 letter ASCII word | [`filters.FilterMatchers`](filters/) | Sherlock space or casing |
| 16–96 distinct keywords of 2–16 ASCII letters, digits or underscores | [`structures.KeywordMatchers`](filters/) | Issue and slice keywords |
| 128–1,024 distinct identifiers of 4–32 ASCII letters, digits or underscores | [`structures.IdentifierMatchers`](filters/) | Rust identifiers |
| Delimited identifier patterns, optionally mixed with fixed literals, up to 64 expanded alternatives | [`structures.StructureMatchers`](filters/) | Rust structure |

### What if two factories fit?

For the 16 distinct keys `KEY10` through `KEY25`, both
`LiteralSets.supports(keys)` and `KeywordMatchers.mayApply(keys)` return
`true`. We checked which factory entered JNI with the RC2 JAR and the
same three hits in each input.

| Input ending in ` KEY12 KEY14 KEY12` | `LiteralSets` | `KeywordMatchers` |
| --- | --- | --- |
| 19 ASCII characters | Java | Java |
| 20,018 ASCII characters | JNI | Java |
| Same long input with the first character replaced by `中` | JNI | JNI |

All paths reported the same rule IDs and spans. For long ASCII strings
with these keys, try `LiteralSets`. If both paths enter JNI, compare both
with Java on your own inputs before choosing the fastest.

### Repeated searches on the same string

When several searches share one long string, call the chosen factory’s
`prepare(text)` once and pass that view to each matcher from the same
factory. The native paths require at least 16,384 UTF-16 units.

| Complete rule set | Factory | When the extra work happens |
| --- | --- | --- |
| One three-character ASCII alphanumeric literal or every case spelling of one 3–6 letter ASCII word | [`prepared.PreparedLiteralMatchers`](prepared/) | First eligible scan |
| One ASCII alphanumeric prefix and suffix separated by `\s+` | [`filters.PreparedGapMatchers`](filters/#repeated-searches-on-the-same-text) | During `prepare(text)` |

The view retains the original text and the projection costs another byte
per UTF-16 unit. Include preparation in your timings. Reusing the same
rules on many **different** documents pays that cost for each document.

### ASCII or Latin-1 bytes

If the data already arrives as bytes and one byte represents one
character, try a byte factory. For multibyte UTF-8, decode first when you
need Unicode matching. Converting a string on every scan can cost more
than the scan saves.

| Complete rule set | Factory | RC2 workload |
| --- | --- | --- |
| 4–16 distinct literals of 4–32 ASCII letters, digits or spaces | [`bytes.ByteLiteralSets`](bytes/) | BGL, HDFS and Thunderbird events |
| 4–8 fields with fixed prefixes or shared suffixes | [`tuples.ByteAnchoredFields`](tuples/#shared-suffixes-on-byte-inputs) | BGL fields |
| 4–15 numeric fields plus one fixed-format numeric tuple at least four characters wide | [`tuples.ByteTupleFields`](tuples/) | Thunderbird fields |
| 5–16 supported decimal and uppercase fields | [`tuples.ByteTupleFields.newRunMatcher()`](tuples/#mixed-runs-on-byte-inputs) | HDFS fields |

Use the factory’s `wrapLatin1(bytes)` only if the array stays unchanged
for the lifetime of the view, including callbacks. Use `copyLatin1(bytes)`
to snapshot reusable storage. Each unsigned byte maps to one Latin-1
character. `ByteLiteralSets.fromLatin1(text)` checks that a string can be
encoded without loss.

On Java 21 we observed longer worst-case allocation delays under synthetic
pressure. If latency matters, compare `newRegionMatcher()` with
`newSingleMatcher()` on the byte factories. It requests bounded copies
instead of critical array access.

## Build the selected module

These experimental add-ons are available as source and require JDK 21
or newer and a C11 compiler. They build independently of Maven and the
Vector API. The core JAR has no native dependency.

| Factory or package | Build directory | Java module |
| --- | --- | --- |
| `NativeMatchers` | [triples](triples/) | `no.rmz.rmatch.jni` |
| `wide` | [wide](wide/) | `no.rmz.rmatch.jni.wide` |
| `events` | [events](events/) | `no.rmz.rmatch.jni.events` |
| `filters` and `structures` | [filters](filters/) | `no.rmz.rmatch.jni.filters` |
| `prepared` | [prepared](prepared/) | `no.rmz.rmatch.jni.prepared` |
| `bytes` | [bytes](bytes/) | `no.rmz.rmatch.jni.bytes` |
| `tuples` | [tuples](tuples/) | `no.rmz.rmatch.jni.tuples` |

Deploy each selected JAR and its matching libraries from the same build
in an application-controlled directory. Ineligible inputs or registrations
use Java. A missing or incompatible library can raise a linkage error on
an eligible scan or during gap preparation.

## Run the byte example

From the repository root, set `JAVA_HOME` to a full JDK. Use a native
shell on Apple Silicon or x86-64 Linux.

```sh
./mvnw -pl rmatch -am -DskipTests package
export RMATCH_JAR="$PWD/rmatch/target/rmatch-3.0.0-RC2.jar"
cd rmatch-jni/bytes
sh build.sh
sh test.sh
"$JAVA_HOME/bin/java" --module-path "$RMATCH_JAR:build/rmatch-jni-bytes.jar" \
  --add-modules no.rmz.rmatch.jni.bytes --enable-native-access=no.rmz.rmatch.jni.bytes \
  -Djava.library.path=build -cp adapter ByteExample
```

The [complete example](bytes/example/ByteExample.java) prints three matches
and `Native byte scans = 1`. The JVM options expose the module and grant
native access only to it. Opt in for one matcher by calling its factory.
No feature property or global registration is required.

For example, given a stable Latin-1 byte array `packet` and an `Action`
named `action`, search for four log levels with the same factory.

```java
try (var matcher = ByteLiteralSets.newSingleMatcher()) {
    for (String key : List.of("WARN", "INFO", "ERROR", "DEBUG"))
        matcher.add(key, action);
    matcher.match(ByteLiteralSets.wrapLatin1(packet));
}
```

Register all patterns before scanning. Use one caller at a time, handle
callbacks in any order and close the matcher after use. Offsets are
half-open `[start, end)`. Byte views count bytes. String and prepared
views count UTF-16 units.

## Check what actually ran

1. Where available, use `supports(...)`, `supportsGap(...)`,
   `supportsCaseFamily(...)` or `mayApply(...)` to screen the rules.
   The actual input still matters.
2. In an isolated test, read the factory’s `nativeScans()` before and
   after a scan. An increase means the search entered native code.
   It may still finish in Java. Some factories also expose `copyCount()`
   for JVM-reported copies and `allocationFallbacks()` for allocation
   failures. These counters are shared across matchers.
3. Compare rule IDs and spans against Java, keeping duplicates and
   ignoring callback order. Use test callbacks without side effects.
   Measure registration, input conversion, the first scan and the
   number of repeat scans you actually expect.

The [benchmark runner](https://github.com/la3lma/rmatch-benchmarks/blob/main/tools/occasional/simd/sweep.py#L16-L25)
chooses a factory per workload. The [published measurements](https://la3lma.github.io/rmatch-performance-measurements/)
show what those choices achieved.

## Check a source build

From `rmatch-jni/` with `JAVA_HOME` and `RMATCH_JAR` exported, run
`sh check.sh`. This exercises the Java fallback, native paths and C
reference checks without external corpora. No shared library is installed.
