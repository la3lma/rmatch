# Exact literal matching on Latin-1 bytes

Experimental add-on for Java rmatch. This builds a separate named module and native library. Nothing in rmatch core or the earlier JNI packages loads this code. The only dependency outside the JDK and compiler is a compatible rmatch core jar. No prior accelerator is required.

## Build and test

Use JDK 21 or newer, a C11 compiler and the platform JNI headers. Set JAVA_HOME to the JDK installation and RMATCH_JAR to the absolute path of the core jar. The recorded Mac build used Apple Clang and the Linux build used the system C compiler with the matching JNI headers. Use a native arm64 shell on Apple Silicon.

```sh
sh build.sh
sh test.sh
```

The outputs are `build/rmatch-jni-bytes.jar` and `build/librmatch_bytes.dylib` on macOS or `build/librmatch_bytes.so` on Linux. Keep the Java and native builds paired. The tests exercise both factories, repeat the native case with bounded region copies, and check native implementations against exhaustive byte comparison. The standalone [example](example/ByteExample.java) is compiled by test.sh.

## Explicit opt-in

```sh
"$JAVA_HOME/bin/java" \
  --module-path "$RMATCH_JAR:build/rmatch-jni-bytes.jar" \
  --add-modules no.rmz.rmatch.jni.bytes \
  --enable-native-access=no.rmz.rmatch.jni.bytes \
  -Djava.library.path=build \
  -cp adapter ByteExample
```

The example should deliver three matches and print a native scan count of one. Native loading requires the byte-specific factory, the fastpath engine, an eligible pattern set and a byte view. Selecting the byte path with a missing or incompatible library can raise a linkage error. Keep engine settings stable for the life of the matcher. A fallback constructs the core matcher on demand.

## Choose the input contract

* `ByteLiteralSets.wrapLatin1(bytes)` borrows a complete, stable byte array. Keep it unchanged while the view is in use, including inside callbacks and by other threads. A retained callback buffer keeps its source array alive. If a producer might reuse the storage, take a snapshot.
* `ByteLiteralSets.copyLatin1(bytes)` clones the input once per call. Reuse the immutable view when appropriate.
* `ByteLiteralSets.fromLatin1(text)` performs a checked encoding round trip. It throws IllegalArgumentException on wide characters or malformed surrogates. This adapter allocates and may dominate the scan time. Existing String workloads should stay on their present path.
* Bytes map to U+0000 through U+00FF. Each offset counts bytes and is also a Latin-1 character offset. UTF-8 text requires proper decoding for Unicode semantics. Use the existing String matcher for it.

## Eligibility and implementation

Use `ByteLiteralSets.newSingleMatcher()`. Register 4–16 distinct literal strings of 4–32 ASCII letters, digits or spaces with non-null actions. The ordinary matcher handles unsupported registrations, duplicate keys, short input under four bytes or other Buffer implementations. It receives the earlier registrations exactly once on first use. The matcher freezes on first scan. Close it after use. Match and close are synchronized. Callbacks execute synchronously on the scanning thread, with the original Buffer and half-open spans. Reentry uses separate scratch. Callback exceptions propagate.

A four-position SIMD filter marks possible starts. If every key has the same width, a single table lookup at the last byte filters out rules with a different ending. Surviving keys receive an exact full comparison, including their middle. On arm64 the verifier uses NEON and on x86-64 it uses SSE2. Keys longer than 16 bytes use two overlapping vectors. Short keys mask lanes outside the literal. A short available tail falls back to bounded memcmp. The native filter selects available NEON, SSSE3 or AVX-512 implementations at runtime with a scalar fallback. The Java side only delivers verified matches.

Each JNI critical section scans at most 8,192 starts plus lookahead. A call returns at most 1,024 matches. The library releases all loans before invoking any action. It keeps no native pointer between calls. If the JVM reports copying the array, subsequent blocks and scans on the matcher use bounded regions. The first such copy can still be as large as the input. Call `ByteLiteralSets.newRegionMatcher()` to use bounded region copies from the start. The copyCount metric counts VM-reported critical copies only. Explicit snapshots, conversions, result transfers and bounded region copies are separate.

## Scope

These are small literal sets. The native path does not implement a general regular-expression engine. The measured performance applies to the tested machines, JDKs, fixtures and callback cost. This module has no Maven release or implicit activation mechanism.
