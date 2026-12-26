import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.PatternFlag;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.jni.filters.FilterMatchers;

/**
 * Run in fresh JVMs for the ordinary and optional factories.
 * Assumes stock HotSpot compact strings and the fastpath engine for native routing.
 * Pass "both" to add the ASCII case family checks.
 */
public final class FeatureOracle {
  private static final boolean ENABLED = Boolean.getBoolean("test.native")
      && "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"));

  private static Matcher selectedMatcher() {
    return ENABLED ? FilterMatchers.newSingleMatcher() : RMatch.newSingleMatcher();
  }

  private static final int WINDOW = 16_384;
  private static final String SPACE = "Sherlock\\s+Holmes";
  private static final String HIT = "Sherlock Holmes";
  private static final String WIDE = "界\ud800!\udc00\ud83d\ude00\u0000";
  private static int scans, callbacks, aborts, nested;

  private static void require(boolean ok, String reason) {
    if (!ok) throw new AssertionError(reason);
  }

  private static void route(long before, int eligible) {
    long entered = FilterMatchers.nativeScans() - before;
    if (entered != (ENABLED ? eligible : 0)) {
      throw new AssertionError("Scan " + scans + " entered JNI " + entered
          + " times, expected " + (ENABLED ? eligible : 0));
    }
  }

  private record Hit(int id, long start, long end) {}
  private static final Comparator<Hit> ORDER = Comparator.comparingInt(Hit::id)
      .thenComparingLong(Hit::start).thenComparingLong(Hit::end);

  private static void compare(List<Hit> expected, List<Hit> actual, String stage) {
    actual.sort(ORDER);
    for (int i = 0; i < Math.min(expected.size(), actual.size()); i++) {
      if (!expected.get(i).equals(actual.get(i))) {
        throw new AssertionError(stage + " scan " + scans + " event " + i + " expected "
            + expected.get(i) + " observed " + actual.get(i));
      }
    }
    require(actual.size() == expected.size(), stage + " at scan " + scans
        + " expected " + expected.size() + " observed " + actual.size());
  }

  // For these fixed words and single nonempty gaps the independent regex has one end
  // per start. Advance by one UTF-16 unit to retain overlapping matches.
  private static final class Check implements AutoCloseable {
    final Matcher stock = RMatch.newSingleMatcher();
    final Matcher selected = selectedMatcher();
    final List<Pattern> rules = new ArrayList<>();
    final List<Hit> hits = new ArrayList<>();
    Buffer active;

    Check(List<String> expressions) throws Exception { this(expressions, false); }

    Check(List<String> expressions, boolean caseInsensitive) throws Exception {
      Set<PatternFlag> flags = caseInsensitive ? Set.of(PatternFlag.CASE_INSENSITIVE) : Set.of();
      for (String expression : expressions) {
        int id = rules.size();
        rules.add(Pattern.compile(expression, caseInsensitive ? Pattern.CASE_INSENSITIVE : 0));
        Action a = (input, start, end) -> {
          require(input == active, "Changed input buffer");
          hits.add(new Hit(id, start, end));
          callbacks++;
        };
        stock.add(expression, flags, a);
        selected.add(expression, flags, a);
      }
    }

    void test(String text, boolean eligible) { test(text, RMatch.stringBuffer(text), eligible); }

    void test(String text, Buffer input, boolean eligible) {
      scans++;
      List<Hit> expected = new ArrayList<>();
      for (int id = 0; id < rules.size(); id++) {
        var search = rules.get(id).matcher(text);
        for (int p = 0; p < text.length() && search.find(p); p = search.start() + 1) {
          expected.add(new Hit(id, search.start(), search.end()));
        }
      }
      active = input;
      long before = FilterMatchers.nativeScans();
      hits.clear();
      stock.match(active);
      route(before, 0);
      compare(expected, hits, "stock");
      hits.clear();
      selected.match(active);
      route(before, eligible ? 1 : 0);
      compare(expected, hits, "selected");
    }

    public void close() {
      stock.close();
      selected.close();
    }
  }

  private static Buffer custom(String text) {
    return new Buffer() {
      public boolean hasCharAt(long p) { return p >= 0 && p < text.length(); }
      public char charAt(long p) {
        require(hasCharAt(p), "Out of bounds on custom buffer");
        return text.charAt((int) p);
      }
    };
  }

  private static void boundaries(Check check, String hit) {
    String compact = hit + "é".repeat(WINDOW * 2) + hit;
    check.test("", false);
    check.test(compact, false);
    check.test(compact + "界", true);
    check.test(compact + "界", custom(compact + "界"), false);
    for (int n = WINDOW - 1; n <= WINDOW + 1; n++) {
      check.test(WIDE + "!".repeat(n - WIDE.length() - hit.length()) + hit, n >= WINDOW);
    }
    for (int shift = 0; shift < 64; shift++) {
      char[] a = new char[3 * WINDOW + 100 + shift];
      Arrays.fill(a, '!');
      a[0] = '界';
      for (int p : new int[]{64 + shift, WINDOW - hit.length() + shift,
          2 * WINDOW - 32 + shift, a.length - hit.length()}) {
        hit.getChars(0, hit.length(), a, p);
      }
      // Same low byte, different UTF-16 unit, at every candidate position.
      for (int i = 0; i < hit.length(); i++) {
        int p = 256 + i * (hit.length() + 1);
        hit.getChars(0, hit.length(), a, p);
        a[p + i] ^= 256;
      }
      check.test(new String(a), true);
    }
    int edge = 32 * WINDOW;
    check.test(hit + "界".repeat(edge - hit.length() - 1) + hit + "!" + hit, true);
  }

  private static void spaces() throws Exception {
    try (Check check = new Check(List.of(SPACE))) {
      boundaries(check, HIT);
      StringBuilder text = new StringBuilder(WIDE);
      for (int c = 0; c < 256; c++) text.append("Sherlock").append((char) c).append("Holmes!");
      for (char c : new char[]{'\u1680','\u2001','\u2028','\u2029','\u3000','\ufeff'}) {
        text.append("Sherlock").append(c).append("Holmes!");
      }
      check.test(text + "Sherlock \r\n\t\013\fHolmes!SherlockHolmes!"
          + "Sherlock" + " ".repeat(3 * WINDOW) + "Holmes!Sherlock   Holme", true);
      check.test("界" + "rlo".repeat(7000) + HIT + "Sherlock X".repeat(1300)
          + "Sherlock" + "\t".repeat(WINDOW + 1), true);
      check.test("界" + "Sherlock".repeat(3000), true);
      check.test(HIT + "界".repeat(WINDOW) + HIT, true);
    }
    try (Check check = new Check(List.of("aba\\s+aba"))) {
      check.test("界" + "aba ".repeat(6000) + "aba", true);
    }
    Random rng = new Random(20261225);
    for (int n = 3; n <= 32; n++) {
      int width = n == 3 ? 32 : n == 32 ? 1 : 1 + rng.nextInt(32);
      String prefix = "aB9".repeat(11).substring(0, n);
      String suffix = "0xZ".repeat(11).substring(0, width);
      String word = prefix + " \n" + suffix;
      char[] data = new char[3 * WINDOW + n];
      Arrays.fill(data, '!');
      for (int i = 0; i < 650; i++) {
        int at = 1 + rng.nextInt(data.length - word.length());
        word.getChars(0, word.length(), data, at);
        if (i % 2 == 0) data[at + rng.nextInt(word.length())] ^= 256;
      }
      data[0] = '界';
      word.getChars(0, word.length(), data, data.length - word.length());
      try (Check check = new Check(List.of(prefix + "\\s+" + suffix))) {
        check.test(new String(data), true);
      }
    }
  }

  private static final class Equivalent implements Action {
    int count;
    public void performMatch(Buffer b, long start, long end) { count++; }
    @Override public boolean equals(Object o) { return o instanceof Equivalent; }
    @Override public int hashCode() { return 1; }
  }

  private static void duplicates(List<String> rules, String text, int count) throws Exception {
    for (boolean optIn : new boolean[]{false, true}) {
      try (Matcher m = optIn ? selectedMatcher() : RMatch.newSingleMatcher()) {
        Equivalent first = new Equivalent();
        Equivalent second = new Equivalent();
        for (String rule : rules) {
          m.add(rule, first);
          m.add(rule, first);
          m.add(rule, second);
        }
        m.match(RMatch.stringBuffer(text));
        require(first.count == count && second.count == count, "Duplicate or lost action");
        scans++;
        callbacks += first.count + second.count;
      }
    }
  }

  private static void fallback() throws Exception {
    String text = WIDE + "x".repeat(18000) + HIT + "!sherlock holmes!SherlockHolmes!"
        + "SherlockXHolmes!ab b!a_bc d!aba 界!";
    for (String rule : List.of("Sherlock.Holmes", "Sherlock\\s*Holmes", "ab\\s+b",
        "a_bc\\s+d", "aba\\s+界", "Sherlock[ ]+Holmes")) {
      try (Check check = new Check(List.of(rule))) {
        check.test(text, false);
      }
    }
    for (String prefix : List.of("a".repeat(33), "abc")) {
      String suffix = prefix.length() == 33 ? "x" : "x".repeat(33);
      try (Check check = new Check(List.of(prefix + "\\s+" + suffix))) {
        check.test(text + prefix + " " + suffix, false);
      }
    }
    try (Check check = new Check(List.of(SPACE), true)) {
      check.test(text, false);
    }
    try (Check check = new Check(List.of(SPACE, "Holmes"))) {
      check.test(text, false);
    }
    duplicates(List.of(SPACE), text, 1);
  }

  private static void frozen(Matcher m) throws Exception {
    try {
      m.add("late", (b, s, e) -> {});
      throw new AssertionError("Registration after first use");
    } catch (IllegalStateException expected) {
      // The first scan always freezes registration.
    }
  }

  /** A callback can abort either the outer scan or a nested scan of a different buffer. */
  private static final class Interruptible implements Action {
    final Matcher matcher;
    final RuntimeException signal = new IllegalArgumentException("intentional abort");
    final Buffer outer, inner;
    final int width, step;
    final boolean[] delivered = new boolean[4096];
    int count, stop, inside;
    boolean nest;

    Interruptible(Matcher matcher, String word) {
      this.matcher = matcher;
      width = word.length();
      step = width + 2;
      outer = RMatch.stringBuffer("界" + (word + "!!").repeat(4096));
      inner = RMatch.stringBuffer("界" + "x".repeat(18000) + (word + "!!!").repeat(900));
    }

    public void performMatch(Buffer b, long start, long end) {
      callbacks++;
      require(end - start == width, "Incorrect width in reentrant scan");
      if (b == inner) {
        require(start >= 18001 && (start - 18001) % (step + 1) == 0, "Wrong inner offset");
        if (++inside == 513) throw signal;
        return;
      }
      require(b == outer && start >= 1 && (start - 1) % step == 0, "Wrong outer offset");
      int slot = Math.toIntExact((start - 1) / step);
      require(slot < delivered.length && !delivered[slot], "Corrupted batch");
      delivered[slot] = true;
      if (++count == stop) throw signal;
      if (count == 3 && nest) {
        try {
          matcher.match(inner);
          throw new AssertionError("Missing nested abort");
        } catch (RuntimeException ex) {
          if (ex != signal || inside != 513) throw ex;
          nested++;
          aborts++;
        }
      }
    }

    void run() throws Exception {
      for (int limit : new int[]{1, 511, 512, 513, 1024, 4096, 0}) {
        Arrays.fill(delivered, false);
        count = inside = 0;
        stop = limit;
        nest = limit == 0;
        scans++;
        long before = FilterMatchers.nativeScans();
        try {
          matcher.match(outer);
          require(stop == 0 && count == delivered.length && inside == 513, "Missing match or abort");
        } catch (RuntimeException ex) {
          if (ex != signal || stop == 0 || count != stop) throw ex;
          aborts++;
        }
        route(before, nest ? 2 : 1);
        frozen(matcher);
      }
    }
  }

  private static void lifecycle(List<String> rules, String word) throws Exception {
    // Failed registration may conservatively disable acceleration for this instance.
    try (Matcher recovery = selectedMatcher()) {
      try {
        recovery.add("[", (b, s, e) -> { throw new AssertionError("Invalid rule retained"); });
        throw new AssertionError("Malformed pattern accepted");
      } catch (RegexpParserException expected) {
        // Failed registration must leave the matcher usable.
      }
      int[] seen = {0};
      for (String rule : rules) recovery.add(rule, (b, s, e) -> seen[0]++);
      recovery.match(RMatch.stringBuffer("界".repeat(WINDOW) + word));
      require(seen[0] == 1, "Lost registration after parse failure");
      scans++;
      callbacks += seen[0];
    }
    Matcher m = selectedMatcher();
    try (m) {
      Interruptible action = new Interruptible(m, word);
      for (String rule : rules) m.add(rule, action);
      action.run();
    }
    m.close();
    frozen(m);
    try {
      m.match(RMatch.stringBuffer(word));
      throw new AssertionError("Scan after close");
    } catch (IllegalStateException expected) {
      // Closed.
    }
  }

  private static List<String> variants(String lower) {
    List<String> rules = new ArrayList<>();
    for (int mask = 0; mask < 1 << lower.length(); mask++) {
      char[] word = lower.toCharArray();
      for (int i = 0; i < word.length; i++) {
        if ((mask & (1 << i)) != 0) word[i] -= 32;
      }
      rules.add(new String(word));
    }
    Collections.shuffle(rules, new Random(600 + lower.length()));
    return rules;
  }

  private static void casing() throws Exception {
    for (String lower : List.of("aaa", "abab", "sherl", "abxyzz")) {
      List<String> rules = variants(lower);
      String text = WIDE + (String.join("!", rules) + "!!").repeat(100)
          + "!".repeat(17000) + String.join("", rules);
      try (Check check = new Check(rules)) {
        check.test(text, true);
        check.test(WIDE + "!!".repeat(17000), true);
        if (lower.equals("sherl")) {
          boundaries(check, "ShErL");
          // The packed scanner owns 63 starts per vector, four vectors per group.
          // Exercise both sides of every seam, including the final full group.
          for (int delta = -1; delta <= 1; delta++) {
            char[] seams = new char[WINDOW + 252 + 4];
            Arrays.fill(seams, '!');
            seams[0] = '界';
            for (int start = 63 + delta; start + 5 <= WINDOW; start += 63) {
              "ShErL".getChars(0, 5, seams, start);
              "shERl".getChars(0, 5, seams, start - 8);
              seams[start - 5] ^= 256; // Same low byte as R, different code unit.
            }
            "sHeRl".getChars(0, 5, seams, seams.length - 5);
            check.test(new String(seams), true);
          }
          check.test(WIDE + "ſherl!SHERŁ!SHEℝL!shErl!shÉrl!".repeat(1000), true);
        }
        if (lower.equals("aaa")) {
          check.test("界" + "aAa".repeat(7000), true);
        }
        if (lower.equals("abab")) {
          check.test("界" + "aB".repeat(11000), true);
        }
      }
      List<String> partial = new ArrayList<>(rules);
      partial.remove(1);
      try (Check check = new Check(partial)) { check.test(text, false); }
      partial.add("zzq");
      try (Check check = new Check(partial)) { check.test(text + "zzq", false); }
    }
    duplicates(variants("sherl"), WIDE + "SHERL!".repeat(6000), 6000);
    lifecycle(variants("sherl"), "ShErL");
  }

  public static void main(String[] args) throws Exception {
    spaces();
    fallback();
    lifecycle(List.of(SPACE), HIT);
    if (args.length > 0 && args[0].equals("both")) casing();
    require(FilterMatchers.copyCount() == 0, "Unexpected copy on the test VM");
    require(ENABLED == (FilterMatchers.nativeScans() > 0), "Unexpected native route");
    System.out.printf("PASS filters scans=%d aborts=%d nested=%d callbacks=%d nativeScans=%d%n",
        scans, aborts, nested, callbacks, FilterMatchers.nativeScans());
  }
}
