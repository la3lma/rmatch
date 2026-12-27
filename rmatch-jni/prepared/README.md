# Prepared literal searches

Use this experimental add-on when several scans can share the same long String. One eligible scan pays for loading the native code and constructing a one-byte index. That cost and the extra memory can outweigh the saving on a short job. For one-off searches, keep your existing matcher.

## Opt in

Build the module with a JDK (21 or newer) and a C11 compiler on macOS or Linux. From the project root, set `JAVA_HOME` and `RMATCH_JAR` to the JDK and the absolute path of the ordinary rmatch JAR.

```sh
cd rmatch-jni/prepared
sh build.sh
sh test.sh
```

Include `build/rmatch-jni-prepared.jar` with the core JAR on the module path. Use `--add-modules no.rmz.rmatch.jni.prepared` for a classpath application, or `requires no.rmz.rmatch.jni.prepared` in its module descriptor. Pass `--enable-native-access=no.rmz.rmatch.jni.prepared` and point `-Djava.library.path` at an application-controlled directory containing the matching `librmatch_prepared` from this build. The library is independent of the other JNI modules.

```java
import no.rmz.rmatch.jni.prepared.PreparedLiteralMatchers;

// Reuse the view instead of preparing the String inside the scan loop.
var input = PreparedLiteralMatchers.prepare(text);
try (var first = PreparedLiteralMatchers.newSingleMatcher();
     var second = PreparedLiteralMatchers.newSingleMatcher()) {
    first.add("abc", onFirst);
    second.add("Z92", onSecond);
    first.match(input);
    second.match(input);
}
```

The application must explicitly choose **both** the factory and the prepared input. Installing the module leaves the ordinary factory and all other JNI factories unchanged. The prepared matcher registers every rule with the ordinary matcher. On the default fastpath engine it can accelerate either of these complete registration sets.

* One three-character literal made of ASCII letters or digits. This search is case-sensitive.
* Every upper/lower spelling of a single three- to six-letter ASCII word, registered once each. Each spelling has its own action. A registration with a case-insensitive flag does not by itself supply these spellings.

Register all rules before searching. Unsupported sets, custom or ordinary buffers, inputs shorter than 16,384 UTF-16 units, and unavailable or denied native loading use Java. Always deploy the matching JAR and binary together. A library with incompatible native symbols can fail at linkage. `nativeScans()` and `copyCount()` expose process-wide counters for this module.

## Memory and callbacks

`prepare` creates a view. On first eligible use it retains one additional byte per UTF-16 code unit plus array and object headers. One immutable view can serve independent matchers concurrently. Use each matcher from one caller at a time. Releasing references to the view releases its copy for garbage collection.

ASCII units are copied exactly. Every other unit becomes a sentinel, including each half of a surrogate pair. The original String backs every callback and substring, so half-open offsets refer to the same UTF-16 positions. The scanner supports overlapping starts. It never interprets an arbitrary UTF-8 byte offset as a Java offset.

The native library uses NEON on little-endian AArch64, AVX-512F and BW where available on x86-64, and a scalar implementation elsewhere. A scan borrows the byte array for at most 16,384 candidate starts at a time and releases it between windows. Results are delivered in Java after release. If a loan is copied, Java resumes at the first unpublished start. Native batches hold up to 512 hits. Dispatching smaller groups in Java lets the callback loop warm up without adding JNI calls.
