// SPDX-License-Identifier: Apache-2.0
import static java.nio.charset.StandardCharsets.ISO_8859_1;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.jni.NativeMatchers;
import no.rmz.rmatch.jni.bytes.ByteLiteralSets;
import no.rmz.rmatch.jni.events.FieldSets;
import no.rmz.rmatch.jni.events.LiteralSets;
import no.rmz.rmatch.jni.filters.FilterMatchers;
import no.rmz.rmatch.jni.filters.PreparedGapMatchers;
import no.rmz.rmatch.jni.prepared.PreparedLiteralMatchers;
import no.rmz.rmatch.jni.selector.AcceleratedRMatch;
import no.rmz.rmatch.jni.structures.IdentifierMatchers;
import no.rmz.rmatch.jni.structures.KeywordMatchers;
import no.rmz.rmatch.jni.structures.StructureMatchers;
import no.rmz.rmatch.jni.tuples.ByteAnchoredFields;
import no.rmz.rmatch.jni.tuples.ByteTupleFields;
import no.rmz.rmatch.jni.tuples.TupleFields;
import no.rmz.rmatch.jni.wide.WideMatchers;

/** Run in one JVM without concurrent scans so the factory counters identify native entry. */
public final class SelectionTest {
  private enum Input { STRING, LATIN1, REUSED_STRING }
  private static final Input STRING = Input.STRING;
  private static final Input LATIN1 = Input.LATIN1;
  private static final Input REUSED_STRING = Input.REUSED_STRING;

  private static AcceleratedRMatch select(List<String> rules, Input kind) {
    return switch (kind) {
      case STRING -> AcceleratedRMatch.forStrings(rules);
      case LATIN1 -> AcceleratedRMatch.forLatin1(rules);
      case REUSED_STRING -> AcceleratedRMatch.forRepeatedStrings(rules);
    };
  }

  private static final String WIDE = "中" + ".".repeat(16383);
  private static final List<String> KEYS = List.of("abcd", "bcde", "WARN", "INFO");
  private static final List<String> FAMILY = List.of("Cat", "cat", "CAT", "CaT", "CAt", "cAt", "caT", "cAT");

  private record Hit(int id, long start, long end) {}
  private static final Comparator<Hit> ORDER =
      Comparator.comparingInt(Hit::id).thenComparingLong(Hit::start).thenComparingLong(Hit::end);

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static List<Hit> reference(List<String> rules, String text) throws Exception {
    var hits = new ArrayList<Hit>();
    try (var matcher = RMatch.newSingleMatcher()) {
      for (int i = 0; i < rules.size(); i++) {
        int id = i;
        matcher.add(rules.get(i), (b, s, e) -> hits.add(new Hit(id, s, e)));
      }
      matcher.match(RMatch.stringBuffer(text));
    }
    hits.sort(ORDER);
    return hits;
  }

  private static Buffer snapshot(AcceleratedRMatch plan, String text) {
    var bytes = text.getBytes(ISO_8859_1);
    var input = plan.copyLatin1(bytes);
    Arrays.fill(bytes, (byte) 0);
    return input;
  }

  /** Compare the entire multiset, including overlapping starts and duplicate rule IDs. */
  private static void exercise(String route, Input kind, List<String> rules, String text,
      LongSupplier scans) throws Exception {
    var expected = reference(rules, text);
    check(!expected.isEmpty(), route + " fixture has no hits");
    var original = new ArrayList<>(rules);
    var plan = select(original, kind);
    original.clear();
    check(route.equals(plan.route()), route + " selected " + plan.route() + " " + plan.explain());
    check(!plan.explain().isBlank(), route + " lacks an explanation");
    Buffer input = switch (kind) {
      case STRING -> RMatch.stringBuffer(text);
      case REUSED_STRING -> plan.prepare(text);
      case LATIN1 -> snapshot(plan, text);
    };
    var hits = new ArrayList<Hit>();
    try (var matcher = plan.compile(id -> (b, s, e) -> {
      check(b == input, route + " replaced the callback buffer");
      check(text.substring(Math.toIntExact(s), Math.toIntExact(e)).equals(b.getString(s, e)),
          route + " callback text");
      hits.add(new Hit(id, s, e));
    })) {
      for (int pass = 0; pass < 2; pass++) {
        hits.clear();
        long before = scans.getAsLong();
        matcher.match(input);
        long entered = scans.getAsLong() - before;
        check(entered == (route.equals("java") ? 0 : 1), route + " native scans " + entered);
        hits.sort(ORDER);
        check(expected.equals(hits), route + " expected " + expected + ", got " + hits);
      }
    }
  }

  private static void routes() throws Exception {
    exercise("triples", STRING, List.of("aba"), WIDE + "ababa", NativeMatchers::nativeScans);
    exercise("wide", STRING, List.of("夏洛克·福尔摩斯"), WIDE + "夏洛克·福尔摩斯", WideMatchers::nativeScans);
    exercise("filters", STRING, List.of("foo\\s+bar"), WIDE + "foo \tbar", FilterMatchers::nativeScans);
    exercise("filters", STRING, FAMILY, WIDE + "cat cAT CAT", FilterMatchers::nativeScans);
    exercise("struct", STRING, List.of("fn [A-Za-z_][A-Za-z0-9_]*\\("),
        WIDE + "fn _Ab9(", StructureMatchers::nativeScans);
    exercise("idents", STRING, IntStream.range(0, 128).mapToObj(i -> "name_" + i).toList(),
        WIDE + "name_127", IdentifierMatchers::nativeScans);
    exercise("keywords", STRING, IntStream.range(0, 16).mapToObj(i -> "K_" + i).toList(),
        WIDE + "K_15", KeywordMatchers::nativeScans);
    exercise("fields", STRING, List.of("blk_[0-9] ", "blk_[0-9]+ ", "blk_[0-9]+[ \\r]", "xblk_[0-9]+ "),
        WIDE + "xblk_7 blk_42\r", FieldSets::nativeScans);
    // All sixteen keys qualify as keywords too. Only LiteralSets enters JNI on compact strings.
    exercise("literals", STRING, IntStream.range(10, 26).mapToObj(i -> "KEY" + i).toList(),
        "z".repeat(20000) + " KEY12 KEY14 KEY12", LiteralSets::nativeScans);
    exercise("direct", LATIN1, KEYS, "ÿabcde\0WARN", ByteLiteralSets::nativeScans);
    var tuples = List.of("node[0-9]", "node[0-9]+/", "[0-9]{2}/[0-9]{2}", "node[0-9]/", "xnode[0-9]+/");
    String sample = "xnode7/12/34/56";
    exercise("tuple", STRING, tuples, WIDE + sample, TupleFields::nativeScans);
    exercise("tuples-byte", LATIN1, tuples, sample, ByteTupleFields::nativeScans);
    exercise("runs-byte", LATIN1, List.of("node[0-9]", "node[0-9]+/", "blk_[0-9]+[ \\r]",
        " [A-Z]+ dfs\\.", "x [A-Z]+ dfs\\."), "x WARN dfs.ÿnode7/blk_42\r", ByteTupleFields::nativeScans);
    exercise("anchored", LATIN1, List.of("core\\.[0-9]+\\r", "C:J[0-9]{2}-U[0-9]{2}",
        "I:J[0-9]{2}-U[0-9]{2}", " KERNEL [A-Z]+[ ]"), "C:J00-U11 core.123\r KERNEL INFO ",
        ByteAnchoredFields::nativeScans);
    exercise("prepared", REUSED_STRING, List.of("abc"), WIDE + "abc", PreparedLiteralMatchers::nativeScans);
    exercise("prepared", REUSED_STRING, FAMILY, WIDE + "CAT cat", PreparedLiteralMatchers::nativeScans);
    exercise("prepared-gap", REUSED_STRING, List.of("foo\\s+bar"), WIDE + "foo\tbar",
        PreparedGapMatchers::nativeScans);
    exercise("java", STRING, List.of("a+", "a+", "a"), "aaa", NativeMatchers::nativeScans);
    exercise("java", LATIN1, List.of("a+", "ÿ"), "ÿaaa", ByteLiteralSets::nativeScans);
  }

  /** A plan and a previous native scan must not affect an ordinary matcher. */
  private static void explicitOnly() throws Exception {
    String text = WIDE + "WARN";
    var plan = AcceleratedRMatch.forStrings(KEYS);
    long before = LiteralSets.nativeScans();
    try (var accelerated = plan.compile(id -> (b, s, e) -> {})) {
      accelerated.match(RMatch.stringBuffer(text));
    }
    check(LiteralSets.nativeScans() == before + 1, "Expected an eligible native scan");
    check(reference(KEYS, text).size() == 1, "Wrong ordinary matcher result");
    check(LiteralSets.nativeScans() == before + 1, "Selection leaked into ordinary matching");
  }

  /** A possible byte field scanner may still reject a short prefix during registration. */
  private static void deferredFieldCheck() throws Exception {
    var rules = List.of("node\\[[0-9]+\\]", "user[0-9]", "port[0-9]", "line[0-9]", "x[0-9]");
    var text = "node[12] user1 port2 line3 x4";
    var expected = reference(rules, text);
    check(expected.size() == 5, "Invalid field fallback fixture");
    var plan = AcceleratedRMatch.forLatin1(rules);
    check(plan.route().equals("runs-byte"), "Expected a tentative run scanner");
    var hits = new ArrayList<Hit>();
    long before = ByteTupleFields.nativeScans();
    try (var matcher = plan.compile(id -> (b, s, e) -> hits.add(new Hit(id, s, e)))) {
      matcher.match(plan.wrapLatin1(text.getBytes(ISO_8859_1)));
    }
    hits.sort(ORDER);
    check(hits.equals(expected), "Incomplete Java fallback after field validation");
    check(ByteTupleFields.nativeScans() == before, "Rejected fields reached native code");
  }

  private static void changingInputs() throws Exception {
    var plan = select(List.of("cat"), STRING);
    int[] hits = {0};
    try (var matcher = plan.compile(i -> (b, s, e) -> hits[0]++)) {
      // Cross the size boundary and change the sampled character on the very same matcher.
      String shortText = "中" + ".".repeat(16379) + "cat";
      String eligible = "中." + shortText.substring(1);
      String compact = "." + eligible.substring(1);
      for (String text : List.of(shortText, eligible, compact, eligible)) {
        long before = NativeMatchers.nativeScans();
        matcher.match(RMatch.stringBuffer(text));
        long delta = NativeMatchers.nativeScans() - before;
        check(delta == (text.equals(eligible) ? 1 : 0), "Unexpected route after input change");
      }
      check(hits[0] == 4, "Replayed or missing hits across fallback");
    }
  }

  private static void wrongInput(Runnable action) {
    try {
      action.run();
      throw new AssertionError("Wrong input contract accepted");
    } catch (IllegalStateException expected) {
      // Changing representation requires an explicit choice.
    }
  }

  private static void inputContracts() throws Exception {
    var plan = select(KEYS, STRING);
    wrongInput(() -> plan.wrapLatin1(new byte[4]));
    wrongInput(() -> plan.copyLatin1(new byte[4]));
    wrongInput(() -> plan.prepare(WIDE));
    wrongInput(() -> select(KEYS, LATIN1).prepare(WIDE));
    var repeated = select(List.of("cat"), REUSED_STRING);
    wrongInput(() -> repeated.wrapLatin1(new byte[4]));
    check(select(List.of(), STRING).route().equals("java"), "Empty rule set");
    var duplicate = new ArrayList<>(IntStream.range(0, 16).mapToObj(i -> "K_" + i).toList());
    duplicate.add(duplicate.get(0));
    check(select(duplicate, STRING).route().equals("java"), "Duplicate keywords");
    check(select(List.of("(?i)cat"), STRING).route().equals("java"),
        "Flags cannot be dropped to qualify for a triple");
    int[] hits = {0};
    try (var matcher = repeated.compile(id -> (b, s, e) -> hits[0]++)) {
      long start = PreparedLiteralMatchers.nativeScans();
      matcher.match(repeated.prepare("cat"));
      matcher.match(RMatch.stringBuffer(WIDE + "cat"));
      check(PreparedLiteralMatchers.nativeScans() == start, "Unexpected prepared scan");
      matcher.match(repeated.prepare(WIDE + "cat"));
      check(hits[0] == 3 && PreparedLiteralMatchers.nativeScans() == start + 1, "Prepared reuse");
    }
  }

  private static void registration() throws Exception {
    var duplicate = select(List.of("cat", "cat"), STRING);
    int[] count = {0};
    Action shared = (buffer, start, end) -> count[0]++;
    var stop = new IllegalArgumentException("stop during registration");
    try {
      duplicate.compile(id -> {
        if (id == 1) throw stop;
        return shared;
      }).close();
      throw new AssertionError("Missing registration failure");
    } catch (IllegalArgumentException ex) {
      check(stop.equals(ex) && count[0] == 0, "Replaced failure or premature callback");
    }
    try (var matcher = duplicate.compile(id -> shared)) {
      matcher.match(RMatch.stringBuffer("cat"));
      check(count[0] == 1, "Re-registering the same action must be idempotent");
      try {
        matcher.add("dog", shared);
        throw new AssertionError("Registration was not frozen");
      } catch (IllegalStateException expected) {
        // The first scan freezes the matcher.
      }
    }
    try (var matcher = duplicate.compile(id -> (b, s, e) -> count[0] += id + 1)) {
      matcher.match(RMatch.stringBuffer("cat"));
      check(count[0] == 4, "Distinct actions or original list indices lost");
    }
    try {
      select(List.of("["), STRING).compile(id -> shared).close();
      throw new AssertionError("Malformed expression accepted");
    } catch (RegexpParserException expected) {
      // Grammar errors must still reach the caller.
    }
  }

  /** A callback's linkage error must never be mistaken for a missing JNI library and retried. */
  private static void noReplay() throws Exception {
    var plan = select(KEYS, LATIN1);
    var input = plan.wrapLatin1("abcde WARN".getBytes(ISO_8859_1));
    var abort = new UnsatisfiedLinkError("from the callback");
    int[] calls = {0};
    try (var matcher = plan.compile(id -> (b, s, e) -> {
      check(b == input, "Lost borrowed view");
      if (++calls[0] == 2) throw abort;
    })) {
      try {
        matcher.match(input);
        throw new AssertionError("Callback failure swallowed");
      } catch (UnsatisfiedLinkError failure) {
        check(abort.equals(failure) && calls[0] == 2, "Callback exception replaced or retried");
      }
      matcher.match(input);
      check(calls[0] == 5, "Unexpected callback count after reuse");
    }
  }

  public static void main(String[] args) throws Exception {
    routes();
    explicitOnly();
    deferredFieldCheck();
    changingInputs();
    inputContracts();
    registration();
    noReplay();
    System.out.println("SelectionTest passed");
  }
}
