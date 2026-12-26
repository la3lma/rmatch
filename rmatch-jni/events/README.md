# Optional JNI matcher for logs

This optional module requires JDK 21 or newer and a compatible rmatch core JAR. Nothing in the core or earlier JNI modules depends on this module. Keep the existing deployment for existing workloads. A caller that opts into this experiment needs this JAR and its own platform-specific native library. It does not replace a previous JAR.

## Build and check

Set JAVA_HOME to a JDK 21 installation, RMATCH_JAR to the absolute path of the rmatch core and optionally CC to the compiler. Run `sh build.sh` from this directory. The output is `build/rmatch-jni-events.jar` and the platform-specific `librmatch_events` under build. Tested on arm64 macOS with Clang and x86-64 Linux with GCC. Run `sh test.sh` to check both routes. Optionally set FIXTURES to include the HDFS field corpus.

## Opt in

Use the [shared build instructions](../README.md) with `no.rmz.rmatch.jni.events`. Choose a factory for each matcher.

* Call `no.rmz.rmatch.jni.events.LiteralSets.newSingleMatcher()` for four to sixteen distinct ASCII literals of four to thirty-two characters containing letters, digits or spaces.
* Call `no.rmz.rmatch.jni.events.FieldSets.newSingleMatcher()` for a limited grammar with one ASCII class or class run between two literal parts. A forward or reverse anchor must supply at least four characters. Plus requires an unambiguous delimiter. See the parser for the exact accepted syntax.

Register expressions and callbacks before the first scan. Use the standard rmatch string buffer and close the matcher after use. The ordinary matcher handles unsupported sets or inputs shorter than 16,384 UTF-16 units. Applications that already use other optional matchers should continue to select those directly for their previous use cases. Only explicitly selected event workloads should enter this module. A missing native binary on an enabled path is an installation error.

## Limits

The low byte of every UTF-16 unit is copied into reusable scratch on every scan. This uses a deprecated String.getBytes overload deliberately. The native filter only selects candidates. Java checks the original characters before each callback. The offsets are UTF-16 start and exclusive end. Reentrant calls detach scratch. As with the ordinary single matcher, callback order is unspecified. A field found by a suffix can be reported later than one found by a prefix. Do not rely on which match comes first when aborting a scan.

This module is experimental. The results apply to the tested hardware, JDKs and corpora. It is not part of any release.
