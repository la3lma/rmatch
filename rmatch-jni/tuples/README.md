# Optional numeric tuple matcher

Optional matcher for a mixed set of four to fifteen literal-anchored digit fields and exactly one fixed-format sequence of numbers, such as a timestamp. The entry point is `no.rmz.rmatch.jni.tuples.TupleFields.newSingleMatcher()`. The String and byte factories load separate native libraries. It depends on the rmatch core. It does not replace the earlier optional modules.

## Build

Set JAVA_HOME to JDK 21 or newer and RMATCH_JAR to an absolute path to the rmatch core JAR. Run `sh build.sh` to build `build/rmatch-jni-tuples.jar` and both `librmatch_tuples` and `librmatch_byte_fields` for your platform. Run `sh test.sh` for native and fallback checks. Optionally set FIXTURES to include the Thunderbird field corpus.

## Opt in

Use the [shared build instructions](../README.md) with `no.rmz.rmatch.jni.tuples`. Select `TupleFields.newSingleMatcher()` for each desired matcher.

## String constraints

Each ordinary field has a literal prefix of four to thirty-two units and a single ASCII digit class, optionally repeated with plus. A plus requires a disjoint delimiter. The numeric tuple contains two to four groups of one to four digits separated by the same colon, slash or hyphen. The parser rejects unsupported syntax and falls back to the ordinary matcher. The input must be a standard string buffer with at least 16,384 UTF-16 units. Registration precedes matching.

The native screen uses lossy low bytes to reject candidates. The original Java characters determine every callback. This projection uses the deprecated four-argument String.getBytes overload by design. The tuple is included in the main scan unless its total width is three characters, in which case a Java separator search is used. Match order is unspecified. Never depend on a particular match being delivered first. This research module is not a release artifact.

## Byte input

Choose `ByteTupleFields.newSingleMatcher()` explicitly for stable ASCII or Latin-1 bytes. Install `librmatch_byte_fields` for this factory. The ordinary matcher and the String factory never select it. For the same rule grammar, the tuple must span at least four characters. Other rule sets, short inputs under four bytes and other buffer types use the ordinary matcher.

Register all rules before scanning, then call `matcher.match(ByteTupleFields.wrapLatin1(bytes))`. Each unsigned byte represents one character. Callback offsets are half-open byte indices. Keep the whole array unchanged while any view is in use, including during callbacks. Use `copyLatin1(bytes)` for a snapshot. Decode multibyte text such as UTF-8 separately when character semantics matter.

SIMD shortlists candidates. Native code checks the original bytes and returns batches of up to 1,024 events. The normal byte factory borrows the array for at most 8,192 starts at a time with 128 bytes of lookahead. The alternative `ByteTupleFields.newRegionMatcher()` copies bounded regions. Both release the input before Java callbacks and before following runs longer than 64 digits. No native state survives a call.
