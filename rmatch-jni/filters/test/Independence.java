import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.filters.FilterMatchers;
import no.rmz.rmatch.jni.structures.StructureMatchers;
import no.rmz.rmatch.jni.structures.IdentifierMatchers;

/** Exercise independent factories and an ordinary matcher in a single JVM. */
public final class Independence {
  private static long count;

  private static void run(Matcher matcher, int type) throws Exception {
    try (matcher) {
      String block;
      if (type == 0) {
        block = "foo    bar ";
        matcher.add("foo\\s+bar", (b, s, e) -> count++);
      } else if (type == 1) {
        block = "fn hello9( ";
        matcher.add("fn [A-Za-z_][A-Za-z0-9_]*\\(", (b, s, e) -> count++);
      } else {
        block = "needle_064 ";
        for (int i = 0; i < 128; i++) {
          String n = Integer.toString(i + 1000).substring(1);
          matcher.add("needle_" + n, (b, s, e) -> count++);
        }
      }
      count = 0;
      matcher.match(RMatch.stringBuffer("界" + block.repeat(4096)));
      if (count != 4096) throw new AssertionError("Event count " + count);
    }
  }

  public static void main(String[] args) throws Exception {
    for (int mask = 0; mask < 8; mask++) {
      long a = FilterMatchers.nativeScans(), b = StructureMatchers.nativeScans(), c = IdentifierMatchers.nativeScans();
      run((mask & 1) != 0 ? FilterMatchers.newSingleMatcher() : RMatch.newSingleMatcher(), 0);
      run((mask & 2) != 0 ? StructureMatchers.newSingleMatcher() : RMatch.newSingleMatcher(), 1);
      run((mask & 4) != 0 ? IdentifierMatchers.newSingleMatcher() : RMatch.newSingleMatcher(), 2);
      for (int i = 0; i < 3; i++) run(RMatch.newSingleMatcher(), i);
      if (FilterMatchers.nativeScans() != a + (mask & 1)
          || StructureMatchers.nativeScans() != b + ((mask >> 1) & 1)
          || IdentifierMatchers.nativeScans() != c + ((mask >> 2) & 1))
        throw new AssertionError("Unexpected routing for factory combination " + mask);
    }
    if (FilterMatchers.copyCount() + StructureMatchers.copyCount()
        + IdentifierMatchers.copyCount() + IdentifierMatchers.allocationFallbacks() != 0)
      throw new AssertionError("Unexpected fallback");
    System.out.println("PASS all eight factory combinations and ordinary calls");
  }
}
