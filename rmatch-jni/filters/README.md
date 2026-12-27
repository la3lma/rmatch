# rmatch-jni-filters

Choose the factory that fits the complete rule set.

* `no.rmz.rmatch.jni.filters.FilterMatchers` accepts one ASCII alphanumeric prefix (3–32 characters) and suffix (1–32) separated by `\s+`, or every ASCII case spelling of one 3–6 letter word.
* `no.rmz.rmatch.jni.structures.StructureMatchers` handles up to 64 expanded alternatives, including ASCII identifiers between delimiters and accompanying fixed literals. For example, `fn [A-Za-z_][A-Za-z0-9_]*\(` matches a function name with its delimiters.
* `no.rmz.rmatch.jni.structures.IdentifierMatchers` accepts 128–1,024 distinct literal substrings of 4–32 ASCII letters, digits or underscores. Matches can overlap and require no word boundaries.
* `no.rmz.rmatch.jni.structures.KeywordMatchers` accepts 16–96 distinct literal substrings of 2–16 ASCII letters, digits or underscores. These are substring searches without implicit word boundaries.

Each class has its own `newSingleMatcher()` method. The first uses `librmatch_filters`. `StructureMatchers` and `IdentifierMatchers` use `librmatch_structures`. Only `KeywordMatchers` loads `librmatch_keywords`.

Call the factory to opt in for one matcher. Ordinary `RMatch` factories stay in Java.

```java
try (var matcher = no.rmz.rmatch.jni.filters.FilterMatchers.newSingleMatcher()) {
    matcher.add("foo\\s+bar", action);
    matcher.match(no.rmz.rmatch.RMatch.stringBuffer(text));
}
```

The default fastpath engine, a standard string buffer of at least 16,384 UTF-16 units and a sampled unit above U+00FF are required for JNI. Unsupported inputs or rules go to ordinary rmatch. The first eligible scan loads the native library and fails if it is missing or incompatible.

## Repeated searches on the same text

`no.rmz.rmatch.jni.filters.PreparedGapMatchers` can amortize a separate input
conversion over many searches. Both the matcher and the view are opt-in.

```java
var view = PreparedGapMatchers.prepare(text);
try (var matcher = PreparedGapMatchers.newSingleMatcher()) {
    matcher.add("foo\\s+bar", action);
    matcher.match(view);
}
```

Share the immutable view across matchers with different rules. It holds the
original String and one extra byte per UTF-16 code unit. Preparation takes a
full pass and stores no matches. Each non-ASCII unit is represented by a
nonmatching byte, including both halves of a surrogate pair. Callbacks receive
the original view with UTF-16 offsets. Prefer the regular String path for
one-off searches.

Calling `prepare` explicitly loads `librmatch_prepared_gaps`. Conversion reads
2,048 code units per chunk. The new factory scans natively only with the
default fastpath engine, a prepared view of at least 16,384 units and one ASCII alphanumeric
prefix (3–32 characters) and suffix (1–32) separated by `\s+`. The gap
accepts space and U+0009 through U+000D. The sampler for ordinary strings is
unnecessary here. Other searches fall back to Java. A missing library raises a
linkage error at preparation. The factory alone does not load the library.

The scanner uses NEON on little-endian AArch64, AVX-512F/BW on supporting
x86-64 CPUs and a scalar loop elsewhere. Each array loan covers at most
16,384 start positions. Java handles long gaps and delivers callbacks after
release. If the VM copies the array, Java finishes the unpublished range.

## Short keyword sets

Choose `KeywordMatchers.newSingleMatcher()` for a large UTF-16 String with many short literal rules. The matcher remembers the index of a sampled character above U+00FF. It checks that position on the current input and repeats the structure matcher's sampling procedure when the hint is absent or stale. It retains neither the text nor a previous eligibility decision. Short inputs, custom buffers and text without a sampled character above U+00FF use the ordinary matcher. A missed sample can affect speed but cannot hide a match.

The native filter checks literal prefixes. Hashes only reject candidates. It verifies full UTF-16 units and delivers all overlapping matches, including multiple rule lengths at one offset. The x86-64 vector filter requires AVX-512F and BW. Little-endian AArch64 with NEON screens 16 starts at a time. Two 64-byte tables index projections of the first pair and admit selected third units. A two-unit rule admits every third unit in both tables. Other CPUs and short tails use the scalar prefix table. A native call borrows the String for at most 8,192 starts per window and releases it before callbacks. Output batches hold up to 6,144 events.

## Build and test

On Linux or macOS, set `JAVA_HOME` to a JDK 21 or newer and `RMATCH_JAR` to the absolute path of the ordinary rmatch JAR. Use a C11 compiler. Run `sh build.sh` to build or `sh test.sh` to build and run C and Java checks.

The tests are self-contained. Set `FIXTURES` to the absolute parent directory of `rust-structure`, `rust-structure-full` and `rust-identifiers` to add corpus checks.

For a JRE-only test host, copy the built JAR, generated `build/include` headers and compiled `build/tests` classes. Set `PRECOMPILED=1`, `JAVA_HOME` to the JRE and `JNI_INCLUDE` to a compatible JDK include directory with platform headers. The script rebuilds native code locally.

Run a classpath application from this directory with the optional module resolved and native access granted to that module.

```sh
"$JAVA_HOME/bin/java" --module-path "$RMATCH_JAR:$PWD/build/rmatch-jni-filters.jar" \
  --add-modules no.rmz.rmatch.jni.filters --enable-native-access=no.rmz.rmatch.jni.filters \
  -Djava.library.path="$PWD/build" -cp app-classes MyApplication
```
