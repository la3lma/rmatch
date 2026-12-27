# rmatch-jni

One three-character literal containing only ASCII letters and digits is eligible.

Call the factory to opt in for one matcher. Ordinary `RMatch` factories stay in Java.

```java
try (var matcher = no.rmz.rmatch.jni.NativeMatchers.newSingleMatcher()) {
    matcher.add("the", action);
    matcher.match(no.rmz.rmatch.RMatch.stringBuffer(text));
}
```

The default fastpath engine, a standard string buffer of at least 16,384 UTF-16 units and a sampled unit above U+00FF are required for JNI. Unsupported inputs or rules go to ordinary rmatch. The first eligible scan loads the native library and fails if it is missing or incompatible.

## Sparse and dense scans

Native code borrows the String for up to 16,384 candidate starts at a time. It releases the String before borrowing again or delivering any callback. On little-endian AArch64 and x86-64, a JNI call can skip up to 64 consecutive empty windows. On other architectures it processes one window. The first nonempty batch returns immediately.

On little-endian AArch64 the scan checks four groups of 16 adjacent pairs together. It skips all 64 starts if none qualify. Otherwise it visits the groups in order and switches to full three-unit comparisons at the third group with candidates. On processors with AVX-512F, BW and VBMI, an empty first window enables a filter on the low bytes of adjacent UTF-16 units. Every candidate is checked against all three original units. The filter returns to full comparisons in dense regions. Other CPUs retain the existing comparison kernels.

## Build and test

On Linux or macOS, set `JAVA_HOME` to a JDK 21 or newer and `RMATCH_JAR` to the absolute path of the ordinary rmatch JAR. Use a C11 compiler. Run `sh build.sh` to build or `sh test.sh` to build and run C and Java checks.

For a JRE-only test host, copy the built JAR, generated `build/include` headers and compiled `build/test` classes. Set `PRECOMPILED=1`, `JAVA_HOME` to the JRE and `JNI_INCLUDE` to a compatible JDK include directory with platform headers. The script rebuilds native code locally.

Run a classpath application from this directory with the optional module resolved and native access granted to that module.

```sh
"$JAVA_HOME/bin/java" --module-path "$RMATCH_JAR:$PWD/build/rmatch-jni.jar" \
  --add-modules no.rmz.rmatch.jni --enable-native-access=no.rmz.rmatch.jni \
  -Djava.library.path="$PWD/build" -cp app-classes MyApplication
```
