import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.PatternFlag;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.jni.prepared.PreparedLiteralMatchers;

/** Run in fresh JVMs with the library present and with an empty native library path. */
public final class PreparedOracle {
  private static final int WINDOW = 16_384;
  private static final boolean NATIVE = Boolean.getBoolean("test.native");
  private static final String WIDE = "\ufeffé界\0\ud800!\udc00\ud83d\ude00";
  private static int checks;

  private static void require(boolean ok, String why) {
    if (!ok) throw new AssertionError(why);
  }

  private static Buffer prepare(String text) {
    Buffer view = PreparedLiteralMatchers.prepare(text);
    require(!view.hasCharAt(-1) && !view.hasCharAt(text.length())
        && !view.hasCharAt(1L << 32), "Invalid buffer bounds");
    require(view.getString(0, text.length()).equals(text), "Preparation changed the input");
    for (int i = 0; i < text.length(); i++) {
      require(view.hasCharAt(i) && view.charAt(i) == text.charAt(i), "Changed UTF-16 unit");
    }
    return view;
  }

  private static void route(long before, int eligible) {
    long actual = PreparedLiteralMatchers.nativeScans() - before;
    int expected = NATIVE ? eligible : 0;
    require(actual == expected, "Expected " + expected + " native scans, got " + actual);
    checks++;
  }

  private static List<String> family(String word) {
    var rules = new ArrayList<String>();
    for (int bits = 0; bits < (1 << word.length()); bits++) {
      char[] chars = word.toCharArray();
      for (int i = 0; i < chars.length; i++) {
        if ((bits & (1 << i)) != 0) chars[i] = (char) (chars[i] & ~32);
      }
      rules.add(new String(chars));
    }
    Collections.rotate(rules, 3); // Rule ID must be independent of slot number.
    return rules;
  }

  private record Hit(int id, long start, long end) {}

  private static final Comparator<Hit> ORDER = Comparator.comparingInt(Hit::id)
      .thenComparingLong(Hit::start).thenComparingLong(Hit::end);

  // String.indexOf gives an independent oracle for literal rules, including overlapping starts.
  private static void literals(String text, Buffer input, List<String> rules, boolean eligible)
      throws Exception {
    var expected = new ArrayList<Hit>();
    var actual = new ArrayList<Hit>();
    try (Matcher m = PreparedLiteralMatchers.newSingleMatcher()) {
      for (int i = 0; i < rules.size(); i++) {
        int id = i + 1;
        String rule = rules.get(i);
        for (int p = text.indexOf(rule); p >= 0; p = text.indexOf(rule, p + 1)) {
          expected.add(new Hit(id, p, p + rule.length()));
        }
        m.add(rule, (b, s, e) -> {
          require(b == input, "Callback received a different buffer");
          require(rule.equals(b.getString(s, e)), "Wrong spelling or slice");
          actual.add(new Hit(id, s, e));
        });
      }
      long before = PreparedLiteralMatchers.nativeScans();
      m.match(input);
      route(before, eligible ? 1 : 0);
    }
    actual.sort(ORDER);
    require(expected.equals(actual), "Mismatched rule IDs or offsets for " + rules.get(0)
        + ", expected " + expected.size() + " hits and received " + actual.size());
  }

  private static void edges(List<String> rules) throws Exception {
    String word = rules.get(0);
    int n = word.length();
    for (int length : new int[]{WINDOW - 1, WINDOW, WINDOW + 1}) {
      String text = word + "!".repeat(length - 2 * n) + word;
      literals(text, prepare(text), rules, length >= WINDOW);
    }
    // Test vector seams, the last start in a loan and the handoff after 32 loans.
    for (int shift = -1; shift <= 1; shift++) {
      char[] data = new char[32 * WINDOW + 2 * n + 256 + shift];
      Arrays.fill(data, '!');
      for (int at : new int[]{16, 63, 126, 189, 252, 512, 1024, 2048, WINDOW,
          WINDOW + 63, WINDOW + 252, 2 * WINDOW, 32 * WINDOW}) {
        word.getChars(0, n, data, at + shift);
      }
      // Each high-byte alias looks like a candidate after an unchecked byte cast.
      for (int i = 0; i < n; i++) {
        int p = 3000 + 16 * i;
        word.getChars(0, n, data, p);
        data[p + i] ^= 256;
      }
      WIDE.getChars(0, WIDE.length(), data, 4095 - WIDE.length() + 1);
      data[6143] = '\ud83c';
      data[6144] = '\udf84';
      word.getChars(0, n, data, 6145);
      word.getChars(0, n, data, data.length - n);
      String text = new String(data);
      literals(text, prepare(text), rules, true);
    }
  }

  private static void inputs() throws Exception {
    edges(List.of("A1z"));
    edges(family("abcde"));
    for (String word : List.of("abc", "aabb", "abcde", "abcdef")) {
      var rules = family(word);
      String all = String.join("!", rules);
      String text = WIDE + all + "!".repeat(WINDOW) + all.repeat(70);
      literals(text, prepare(text), rules, true);
    }
    for (String word : List.of("aaa", "aba", "012", "AbC")) {
      String text = WIDE + word.repeat(5800) + "!".repeat(WINDOW) + word;
      literals(text, prepare(text), List.of(word), true);
    }
    String overlaps = "Aa".repeat(WINDOW) + "a";
    literals(overlaps, prepare(overlaps), family("aaa"), true);
    String text = "abc!ABC!A1z!" + WIDE + "!".repeat(WINDOW) + "aBc!abc";
    Buffer shared = prepare(text);
    literals(text, shared, List.of("abc"), true);
    literals(text, shared, family("abc"), true);
    literals(text, shared, List.of("A1z"), true);
    literals(text, shared, List.of("zzz"), true);
    literals(text, shared, List.of("abc"), true);
    literals(text, RMatch.stringBuffer(text), family("abc"), false);
    literals(text, RMatch.stringBuffer(text), List.of("abc"), false);
    Buffer custom = new Buffer() {
      @Override public boolean hasCharAt(long i) { return i >= 0 && i < text.length(); }
      @Override public char charAt(long i) { return text.charAt(Math.toIntExact(i)); }
    };
    literals(text, custom, List.of("abc"), false);
  }

  private static final class EqualAction implements Action {
    int count;
    @Override public void performMatch(Buffer b, long s, long e) {
      require(b.getString(s, e).equals("abc"), "Incorrect duplicate callback");
      count++;
    }
    @Override public boolean equals(Object other) { return other instanceof EqualAction; }
    @Override public int hashCode() { return 1; }
  }

  private static void fallback() throws Exception {
    String text = WIDE + "!".repeat(WINDOW) + "abc!ABC!abc!axc!a_c!界bc!abcdefg";
    Buffer input = prepare(text);
    for (String word : List.of("ab", "abcd", "a_c", "界bc", "abcdefg")) {
      literals(text, input, List.of(word), false);
    }
    literals(text, input, List.of("abc", "axc"), false);
    literals(text, input, family("abc").subList(0, 7), false);
    var mixed = family("abc");
    mixed.set(3, "axc");
    literals(text, input, mixed, false);
    var repeated = family("abc");
    repeated.add("abc");
    literals(text, input, repeated, false);

    long before = PreparedLiteralMatchers.nativeScans();
    try (Matcher m = PreparedLiteralMatchers.newSingleMatcher()) {
      EqualAction a = new EqualAction(), b = new EqualAction();
      m.add("abc", a);
      m.add("abc", a);
      m.add("abc", b);
      m.match(input);
      require(a.count == 3 && b.count == 3, "Identity or duplicate registration lost");
    }
    for (boolean flags : new boolean[]{false, true}) {
      try (Matcher m = PreparedLiteralMatchers.newSingleMatcher()) {
        int[] count = {0};
        Action a = (b, s, e) -> {
          require(b == input && e - s == 3, "Wrong fallback span or buffer");
          count[0]++;
        };
        if (flags) m.add("abc", Set.of(PatternFlag.CASE_INSENSITIVE), a);
        else m.add("a.c", a);
        m.match(input);
        require(count[0] == (flags ? 4 : 5), "Flag or metacharacter treated as a literal");
      }
    }
    route(before, 0);
  }

  private static void frozen(Matcher m) throws Exception {
    try {
      m.add("xyz", (b, s, e) -> {});
      throw new AssertionError("Accepted registration after first scan");
    } catch (IllegalStateException expected) {
      // Registration freezes even on an empty or aborted first scan.
    }
  }

  private static void lifecycle() throws Exception {
    Matcher m = PreparedLiteralMatchers.newSingleMatcher();
    try {
      try {
        m.add("[", (b, s, e) -> { throw new AssertionError("Invalid rule retained"); });
        throw new AssertionError("Accepted an invalid expression");
      } catch (RegexpParserException expected) {
        // Recovery must still use the original registration semantics.
      }
      int[] count = {0};
      m.add("abc", (b, s, e) -> count[0]++);
      m.match(prepare(""));
      frozen(m);
      m.match(prepare("!".repeat(WINDOW) + "abc"));
      require(count[0] == 1, "Registration after parse failure lost");
    } finally {
      m.close();
    }
    m.close();
    frozen(m);
    try {
      m.match(RMatch.stringBuffer("abc"));
      throw new AssertionError("Closed matcher scanned");
    } catch (IllegalStateException expected) {
      // Closed matchers refuse scans.
    }
  }

  private static void callbacks(List<String> rules) throws Exception {
    String word = rules.get(0);
    int step = word.length() + 1;
    Buffer outer = prepare(WIDE + (word + "!").repeat(4096));
    Buffer inner = prepare("!".repeat(WINDOW + 1) + (word + "!!").repeat(1100));
    var abort = new IllegalArgumentException("intentional abort");
    try (Matcher m = PreparedLiteralMatchers.newSingleMatcher()) {
      boolean[] visited = new boolean[4096];
      int[] count = {0, 0}, stop = {0};
      Action callback = (b, s, e) -> {
        require(b == outer || b == inner, "Lost buffer in nested scan");
        require(word.equals(b.getString(s, e)), "Wrong match in nested scan");
        if (b == inner) {
          require(s >= WINDOW + 1 && (s - WINDOW - 1) % (step + 1) == 0, "Inner offset");
          if (++count[1] == 513) throw abort;
          return;
        }
        require(s >= WIDE.length() && (s - WIDE.length()) % step == 0, "Outer offset");
        int slot = Math.toIntExact((s - WIDE.length()) / step);
        require(slot < visited.length && !visited[slot], "Duplicate or overwritten batch");
        visited[slot] = true;
        if (++count[0] == stop[0]) throw abort;
        if (stop[0] == 0 && count[0] == 3) {
          try {
            m.match(inner);
            throw new AssertionError("Missing nested abort");
          } catch (RuntimeException ex) {
            if (ex != abort || count[1] != 513) throw ex;
          }
        }
      };
      for (String rule : rules) m.add(rule, callback);
      for (int limit : new int[]{1, 511, 512, 513, 1024, 4096, 0}) {
        Arrays.fill(visited, false);
        stop[0] = limit;
        count[0] = count[1] = 0;
        long before = PreparedLiteralMatchers.nativeScans();
        try {
          m.match(outer);
          require(limit == 0 && count[0] == 4096 && count[1] == 513, "Hit or abort missing");
        } catch (RuntimeException ex) {
          if (ex != abort || limit == 0 || count[0] != limit) throw ex;
        }
        route(before, limit == 0 ? 2 : 1);
        frozen(m);
      }
    }
  }

  // Race different matchers on the very first use of a single shared view.
  private static void concurrentPreparation() throws Exception {
    Buffer input = prepare(("xabc!" + WIDE + "Z92").repeat(4096));
    var ready = new CountDownLatch(4);
    var start = new CountDownLatch(1);
    var tasks = new ArrayList<Future<Integer>>();
    long before = PreparedLiteralMatchers.nativeScans();
    try (var pool = Executors.newFixedThreadPool(4)) {
      for (String rule : List.of("abc", "Z92", "xab", "abc")) {
        tasks.add(pool.submit(() -> {
          ready.countDown();
          try (Matcher m = PreparedLiteralMatchers.newSingleMatcher()) {
            int[] hits = {0};
            m.add(rule, (b, s, e) -> {
              require(b == input && b.getString(s, e).equals(rule), "Partial or aliased view");
              hits[0]++;
            });
            start.await();
            m.match(input);
            m.match(input);
            return hits[0];
          }
        }));
      }
      ready.await();
      start.countDown();
      for (var task : tasks) require(task.get() == 8192, "Shared view lost hits");
    }
    route(before, 8);
  }

  public static void main(String[] args) throws Exception {
    concurrentPreparation();
    inputs();
    fallback();
    lifecycle();
    callbacks(List.of("a1Z"));
    callbacks(family("abcde"));
    long scans = PreparedLiteralMatchers.nativeScans(), copies = PreparedLiteralMatchers.copyCount();
    require(NATIVE ? scans > 0 : scans == 0, "Unexpected native availability");
    require(copies >= 0 && copies <= scans, "Invalid copy counter");
    System.out.printf("Prepared literal oracle passed, checks=%d scans=%d copies=%d%n",
        checks, scans, copies);
  }
}
