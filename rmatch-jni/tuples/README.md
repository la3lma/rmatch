# Optional numeric tuple matcher

Optional matcher for a mixed set of four to fifteen literal-anchored digit fields and exactly one fixed-format sequence of numbers, such as a timestamp. The entry point is `no.rmz.rmatch.jni.tuples.TupleFields.newSingleMatcher()`. The String and byte factories load separate native libraries. It depends on the rmatch core. It does not replace the earlier optional modules.

## Build

Set JAVA_HOME to JDK 21 or newer and RMATCH_JAR to an absolute path to the rmatch core JAR. Run `sh build.sh` to build `build/rmatch-jni-tuples.jar` and the four libraries `librmatch_tuples`, `librmatch_byte_fields`, `librmatch_run_fields` and `librmatch_anchored_fields` for your platform. Run `sh test.sh` for native and fallback checks. Optionally set FIXTURES to include the Thunderbird field corpus.

## Opt in

Use the [shared build instructions](../README.md) with `no.rmz.rmatch.jni.tuples`. Select `TupleFields.newSingleMatcher()` for each desired matcher.

## String constraints

Each ordinary field has a literal prefix of four to thirty-two units and a single ASCII digit class, optionally repeated with plus. A plus requires a disjoint delimiter. The numeric tuple contains two to four groups of one to four digits separated by the same colon, slash or hyphen. The parser rejects unsupported syntax and falls back to the ordinary matcher. The input must be a standard string buffer with at least 16,384 UTF-16 units. Registration precedes matching.

The native screen uses lossy low bytes to reject candidates. The original Java characters determine every callback. This projection uses the deprecated four-argument String.getBytes overload by design. The tuple is included in the main scan unless its total width is three characters, in which case a Java separator search is used. Match order is unspecified. Never depend on a particular match being delivered first. This research module is not a release artifact.

## Byte input

Choose `ByteTupleFields.newSingleMatcher()` explicitly for stable ASCII or Latin-1 bytes. Install `librmatch_byte_fields` for this factory. The ordinary matcher and the String factory never select it. For the same rule grammar, the tuple must span at least four characters. Other rule sets, short inputs under four bytes and other buffer types use the ordinary matcher.

Register all rules before scanning, then call `matcher.match(ByteTupleFields.wrapLatin1(bytes))`. Each unsigned byte represents one character. Callback offsets are half-open byte indices. Keep the whole array unchanged while any view is in use, including during callbacks. Use `copyLatin1(bytes)` for a snapshot. Decode multibyte text such as UTF-8 separately when character semantics matter.

SIMD shortlists candidates. Native code checks the original bytes and returns batches of up to 1,024 events. The normal byte factory borrows the array for at most 8,192 starts at a time with 128 bytes of lookahead. The alternative `ByteTupleFields.newRegionMatcher()` copies bounded regions. Both release the input before Java callbacks and before following runs longer than 64 digits. No native state survives a call.

## Mixed runs on byte inputs

Use `ByteTupleFields.newRunMatcher()` for 5–16 distinct fields on the same Latin-1 byte views. This separate factory accepts decimal fields as above and expressions such as ` [A-Z]+ dfs\.`. The uppercase run requires a literal on each side. The left literal spans 1–32 units and the right spans 4–32. Neither character touching the run can be an uppercase ASCII letter. These delimiters let the matcher recover a unique start without scanning backward repeatedly within one run. Unsupported rule sets and other buffers use the ordinary matcher.

Install the separate `librmatch_run_fields` library for this factory. The existing tuple factory keeps its original kernel. Native code checks the exact right literal. Java checks the preceding uppercase run and left literal after the array is released. Results include overlapping spans and may arrive in anchor order.

## Shared suffixes on byte inputs

For log fields with a fixed prefix or a shared ending, opt in with `ByteAnchoredFields.newSingleMatcher()` and install `librmatch_anchored_fields`. Use `ByteAnchoredFields.wrapLatin1(bytes)` or `copyLatin1(bytes)` under the same ownership and offset rules as above. The region factory is `ByteAnchoredFields.newRegionMatcher()`.

Four to eight distinct expressions qualify. Each expands to 4–32 ASCII units, counting a repeated class once. The compiler accepts letters, digits, space, underscore, hyphen, colon, slash, escaped period and carriage return. Supported classes are `[0-9]`, `[0-9A-F]`, `[0-9a-fA-F]`, `[A-Z]`, a pair of uppercase letters and a literal space. A class can have an exact repetition from one to nine. One of the four range classes may instead use `+` after at least four fixed units, followed by a single disjoint literal delimiter at the end. Unsupported sets use ordinary Java.

The compiler chooses a four-unit window from the expressions. When several fixed fields end in the same sequence of at least four units, it checks that suffix once and tests each possible left extension independently. For example, both a full equipment identifier and its shorter component can match at the same end position. The region variant includes up to 32 bytes of lookbehind and 96 bytes of lookahead. Runs over 64 units finish in Java after releasing the input. Select this factory only for its intended field grammar. It does not replace either numeric tuple factory.
