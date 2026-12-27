# Opt-in JNI matchers

These experimental, source-only add-ons require JDK 21 or newer and a C11 compiler. They build independently of Maven and the Vector API. The core JAR has no native dependency. Choose one factory for one matcher. Calling `RMatch.newSingleMatcher()` always keeps the ordinary implementation, even when every add-on is installed.

## Choose a factory

Call `newSingleMatcher()` on the class below. All class names are relative to `no.rmz.rmatch.jni`. Use the default fastpath engine. A factory checks the registrations and input before using its specialized search. Ineligible searches fall back to Java. For eligible searches the matching native library must be installed, or the first scan can fail with a linkage error.

| Input and search | Factory class | Build directory | Module |
|---|---|---|---|
| Stable ASCII or Latin-1 bytes, 4–16 literal keys | `bytes.ByteLiteralSets` | [bytes](bytes/) | `no.rmz.rmatch.jni.bytes` |
| String, 4–16 literal keys | `events.LiteralSets` | [events](events/) | `no.rmz.rmatch.jni.events` |
| String, anchored fields with ASCII classes | `events.FieldSets` | [events](events/) | `no.rmz.rmatch.jni.events` |
| Stable ASCII or Latin-1 bytes, numeric fields plus a fixed-format tuple | `tuples.ByteTupleFields` | [tuples](tuples/) | `no.rmz.rmatch.jni.tuples` |
| Stable ASCII or Latin-1 bytes, 4–8 anchored ASCII fields with optional shared suffixes | `tuples.ByteAnchoredFields` | [tuples](tuples/) | `no.rmz.rmatch.jni.tuples` |
| String, numeric fields plus a fixed-format tuple | `tuples.TupleFields` | [tuples](tuples/) | `no.rmz.rmatch.jni.tuples` |
| Three ASCII letters or digits | `NativeMatchers` | [triples](triples/) | `no.rmz.rmatch.jni` |
| Wide literal | `wide.WideMatchers` | [wide](wide/) | `no.rmz.rmatch.jni.wide` |
| Whitespace gap or complete ASCII case family | `filters.FilterMatchers` | [filters](filters/) | `no.rmz.rmatch.jni.filters` |
| Reused text, one ASCII triple or all ASCII case spellings | `prepared.PreparedLiteralMatchers` | [prepared](prepared/) | `no.rmz.rmatch.jni.prepared` |
| Repeated whitespace-gap searches on prepared text | `filters.PreparedGapMatchers` | [filters](filters/) | `no.rmz.rmatch.jni.filters` |
| Restricted structural patterns | `structures.StructureMatchers` | [filters](filters/) | `no.rmz.rmatch.jni.filters` |
| 128–1,024 literal identifiers | `structures.IdentifierMatchers` | [filters](filters/) | `no.rmz.rmatch.jni.filters` |
| 16–96 short literal keywords on UTF-16 text | `structures.KeywordMatchers` | [filters](filters/) | `no.rmz.rmatch.jni.filters` |

Register the complete pattern set before scanning. Use one caller at a time, close the matcher after use and handle callbacks in any order. Offsets are half-open. For String input use `RMatch.stringBuffer(text)`, or the selected factory’s `prepare(text)` for a reusable view. Both report UTF-16 offsets. See each module for eligibility limits.

## Run the byte example

From the repository root, set `JAVA_HOME` to a full JDK. Use a native shell on Apple Silicon or x86-64 Linux.

```sh
./mvnw -pl rmatch -am -DskipTests package
export RMATCH_JAR="$PWD/rmatch/target/rmatch-3.0.0-SNAPSHOT.jar"
cd rmatch-jni/bytes
sh build.sh
sh test.sh
"$JAVA_HOME/bin/java" --module-path "$RMATCH_JAR:build/rmatch-jni-bytes.jar" \
  --add-modules no.rmz.rmatch.jni.bytes --enable-native-access=no.rmz.rmatch.jni.bytes \
  -Djava.library.path=build -cp adapter ByteExample
```

The JVM options expose the module and grant native access only to it. The application opts in by calling the factory. No feature property or global registration is required.

```java
try (var matcher = ByteLiteralSets.newSingleMatcher()) {
    for (String key : List.of("WARN", "INFO", "ERROR", "DEBUG"))
        matcher.add(key, action);
    matcher.match(ByteLiteralSets.wrapLatin1(packet));
}
```

Borrow only an array that will stay unchanged for the entire lifetime of the view, including callbacks. Use `copyLatin1` to snapshot reusable storage. Each unsigned byte maps to one Latin-1 character. Decode UTF-8 first when you need Unicode semantics. Converting a String for every scan can cost more than the scan saves. On Java 21 we observed longer worst allocation delays under synthetic pressure. Use `newRegionMatcher()` to request bounded copies in place of critical array access and measure the trade-off on your workload.

## Check a source build

From this directory with `JAVA_HOME` and `RMATCH_JAR` exported, run `sh check.sh`. This exercises the Java fallback, native paths and C reference checks without external corpora. No shared library is installed. Deploy each selected JAR and its matching libraries from the same build, using an application-controlled library directory.

[Measurements and methodology](https://la3lma.github.io/rmatch-performance-measurements/)
