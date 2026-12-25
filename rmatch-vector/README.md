# Experimental UTF-16 array matcher

This development module is for callers who already own UTF-16 `char[]` input
and scan many large documents with one matcher. It is separate from the
published `no.rmz:rmatch` JAR and excluded from the default Maven reactor.
There is no `rmatch-vector` dependency to download from Maven Central.

## Build and run

From the repository root on JDK 21 or newer, with the incubator module available, run

```sh
./mvnw -Pvector -pl rmatch-vector -am clean verify
```

Put the matching `rmatch` and `rmatch-vector` JARs on the classpath. A Java
module system application can use the module path and declare
`requires no.rmz.rmatch.vector;`. Launch with both options to enable vector loads.

```sh
java --add-modules=jdk.incubator.vector -Drmatch.experimental.vector=true …
```

```java
import no.rmz.rmatch.vector.ArrayBuffers;

class CountWords {
  static long count(Iterable<char[]> documents) throws Exception {
    long[] hits = {0};
    try (var matcher = ArrayBuffers.newSingleMatcher()) {
      matcher.add("the", (buffer, start, end) -> hits[0]++);
      for (char[] doc : documents) {
        matcher.match(ArrayBuffers.wrap(doc, 0, doc.length));
      }
    }
    return hits[0];
  }
}
```

The module and the property are checked on first eligible use in the JVM.
Leaving either out selects scalar array scanning. The default `RMatch`
factory has no dependency on this module and ignores the property.

## Contract and trade-offs

- Only one unflagged, three-character literal with one distinct action
  specializes a slice. Eligible characters are ASCII letters, digits, spaces
  and underscores. Arrays shorter than 8,192 units use the scalar loop.
  Other expressions or inputs go through the ordinary matcher. General
  regex matching on custom buffers can be slower than on Strings.
- `wrap(array, offset, length)` borrows the slice. Keep it unchanged until
  all readers, including callbacks retaining a view, have finished. Offsets
  are relative to the slice, in UTF-16 code units. A callback receives
  the original view. Calling `getString` creates a String.
- Use the ordinary String matcher if that is your input. Converting each
  String to an array consumes time and memory. Vector initialization can
  outweigh savings for hundreds of scans. Measure whole jobs, including
  setup, on your own data. The [initial tester study](../docs/labnotebook/2026-12-25-utf16-arrays.md)
  records the evidence behind the experiment.
