# Optional numeric tuple matcher

Optional matcher for a mixed set of four to fifteen literal-anchored digit fields and exactly one fixed-format sequence of numbers, such as a timestamp. The entry point is `no.rmz.rmatch.jni.tuples.TupleFields.newSingleMatcher()`. This module has its own native library. It depends on the rmatch core. It does not replace the earlier optional modules.

## Build

Set JAVA_HOME to JDK 21 or newer and RMATCH_JAR to an absolute path to the rmatch core JAR. Run `sh build.sh` to build `build/rmatch-jni-tuples.jar` and `librmatch_tuples` for your platform. Run `sh test.sh` for native and fallback checks. Optionally set FIXTURES to include the Thunderbird field corpus.

## Opt in

Use the [shared build instructions](../README.md) with `no.rmz.rmatch.jni.tuples`. Select `TupleFields.newSingleMatcher()` for each desired matcher.

## Constraints

Each ordinary field has a literal prefix of four to thirty-two units and a single ASCII digit class, optionally repeated with plus. A plus requires a disjoint delimiter. The numeric tuple contains two to four groups of one to four digits separated by the same colon, slash or hyphen. The parser rejects unsupported syntax and falls back to the ordinary matcher. The input must be a standard string buffer with at least 16,384 UTF-16 units. Registration precedes matching.

The native screen uses lossy low bytes to reject candidates. The original Java characters determine every callback. This projection uses the deprecated four-argument String.getBytes overload by design. The tuple is included in the main scan unless its total width is three characters, in which case a Java separator search is used. Match order is unspecified. Never depend on a particular match being delivered first. This research module is not a release artifact.
