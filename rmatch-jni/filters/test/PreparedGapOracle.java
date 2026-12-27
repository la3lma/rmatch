import java.util.ArrayList;
import java.util.Comparator;
import java.util.regex.Pattern;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.filters.PreparedGapMatchers;

/** Run with "fallback" in a fresh JVM with an empty native library path. */
public final class PreparedGapOracle {
  private static final int MIN = 16_384;
  private static final String GAP = "Sherlock\\s+Holmes";
  private static final String HIT = "Sherlock Holmes";
  private static final String WIDE = "界\ud800!\udc00\ud83d\ude00\0";

  private static void require(boolean ok, String reason) {
    if (!ok) throw new AssertionError(reason);
  }

  private static Buffer prepare(String text) {
    Buffer view = PreparedGapMatchers.prepare(text);
    require(!view.hasCharAt(-1) && !view.hasCharAt(text.length())
        && !view.hasCharAt(1L << 32), "Invalid UTF-16 bounds");
    require(text.equals(view.getString(0, text.length())), "Changed text");
    for (int i = 0; i < text.length(); i++) {
      require(view.hasCharAt(i) && view.charAt(i) == text.charAt(i), "Changed code unit");
    }
    return view;
  }

  private static void route(long before, int expected) {
    long delta = PreparedGapMatchers.nativeScans() - before;
    require(delta == expected, "Expected " + expected + " JNI scans, got " + delta);
  }

  private record Hit(String rule, long start, long end) {}

  private static void check(String text, Buffer view, int scans, String... rules) throws Exception {
    var expected = new ArrayList<Hit>();
    var actual = new ArrayList<Hit>();
    try (Matcher m = PreparedGapMatchers.newSingleMatcher()) {
      for (String rule : rules) {
        var search = Pattern.compile(rule).matcher(text);
        // Resume one code unit after the start so overlapping hits survive.
        for (int p = 0; p < text.length() && search.find(p); p = search.start() + 1) {
          expected.add(new Hit(rule, search.start(), search.end()));
        }
        m.add(rule, (b, s, e) -> {
          require(b == view, "Callback lost original buffer");
          actual.add(new Hit(rule, s, e));
        });
      }
      long before = PreparedGapMatchers.nativeScans();
      m.match(view);
      route(before, scans);
    }
    var order = Comparator.comparing(Hit::rule).thenComparingLong(Hit::start);
    expected.sort(order);
    actual.sort(order);
    require(expected.equals(actual), "Expected " + expected + ", got " + actual);
  }

  private static String sized(int length) {
    return HIT + "!".repeat(length - 2 * HIT.length()) + HIT;
  }

  private static void fallback(boolean library) throws Exception {
    if (!library) {
      String text = WIDE + sized(MIN);
      check(text, RMatch.stringBuffer(text), 0, GAP);
      check(text, RMatch.stringBuffer(text), 0, "Sherlock.Holmes");
      route(0, 0);
      return;
    }
    check("", prepare(""), 0, GAP);
    String shortText = sized(MIN - 1);
    check(shortText, prepare(shortText), 0, GAP);
    String text = WIDE + sized(MIN) + "!ab b!" + "a".repeat(33) + " z!abc " + "z".repeat(33);
    check(text, RMatch.stringBuffer(text), 0, GAP);
    Buffer view = prepare(text);
    check(text, view, 0, GAP, "abc\\s+z");
    check(text, view, 0, "ab\\s+b");
    check(text, view, 0, "a".repeat(33) + "\\s+z");
    check(text, view, 0, "abc\\s+" + "z".repeat(33));
    check(text, view, 0, "Sherlock.Holmes");
    route(0, 0);
  }

  private static void boundaries() throws Exception {
    for (int n : new int[]{MIN, MIN + 1, 2 * MIN + 31}) {
      String text = sized(n);
      check(text, prepare(text), 1, GAP);
    }
    // Preserve unpaired surrogates, low-byte aliases and a real pair.
    for (String lead : new String[]{"?é界\ud800!\udc00", WIDE}) {
      String text = lead + "Sherlock\u0120Holmes!\u0153herlock Holmes!" + sized(MIN);
      check(text, prepare(text), 1, GAP);
    }
    for (int i = -1; i <= 1; ++i) {
      String text = "!".repeat(2047 + i) + "\ud83d\ude00" + HIT + sized(MIN);
      check(text, prepare(text), 1, GAP);
    }
    var aliases = new StringBuilder(WIDE);
    for (int i = 0; i < HIT.length(); i++) {
      char[] alias = HIT.toCharArray();
      alias[i] ^= 256;
      aliases.append(alias).append('!');
    }
    String prefix = "A3".repeat(16), suffix = "7z".repeat(16);
    for (int n : new int[]{15, 16, 17, 18}) {
      aliases.append("Sherlock").append(" ".repeat(n)).append("Holmes!");
      aliases.append("Sherlock").append(" ".repeat(n)).append("Holme\u0173!");
    }
    String text = aliases + "!".repeat(MIN - aliases.length() - 1)
        + HIT + "!Sherlock\013Holmes!Sherlock" + " \t\n\r\f\013".repeat(MIN)
        + "Holmes!" + prefix + "\t" + suffix + "!ab2 9";
    Buffer view = prepare(text);
    check(text, view, 1, GAP);
    check(text, view, 1, prefix + "\\s+" + suffix);
    check(text, view, 1, "ab2\\s+9");
    check(text, view, 1, "absent\\s+word");
    check(text, view, 1, GAP);
    String truncated = "Sherlock" + " ".repeat(2 * MIN);
    check(truncated, prepare(truncated), 1, GAP);
  }

  private static void callbacks() throws Exception {
    Buffer outer = prepare("aba ".repeat(5000) + "aba");
    Buffer inner = prepare(WIDE + "aba\t".repeat(4200) + "aba");
    var abort = new RuntimeException("intentional abort");
    try (Matcher m = PreparedGapMatchers.newSingleMatcher()) {
      int[] counts = {0, 0};
      boolean[] nest = {false};
      m.add("aba\\s+aba", (b, s, e) -> {
        require(b == outer || b == inner, "Unknown buffer");
        int i = b == outer ? 0 : 1;
        require(s == 4L * counts[i] + i * WIDE.length() && e == s + 7, "Corrupted batch");
        if (++counts[i] == 513 && (i == 1 || !nest[0])) throw abort;
        if (nest[0] && i == 0 && counts[0] == 3) {
          try {
            m.match(inner);
            throw new AssertionError("Missing nested abort");
          } catch (RuntimeException ex) {
            if (ex != abort) throw ex;
          }
        }
      });
      long before = PreparedGapMatchers.nativeScans();
      try {
        m.match(outer);
        throw new AssertionError("Missing abort");
      } catch (RuntimeException ex) {
        if (ex != abort) throw ex;
      }
      route(before, 1);
      counts[0] = 0;
      nest[0] = true;
      m.match(outer);
      route(before, 3);
      require(counts[0] == 5000 && counts[1] == 513, "Lost overlapping or nested hits");
    }
  }

  public static void main(String[] args) throws Exception {
    fallback(args.length == 0);
    if (args.length == 0) {
      boundaries();
      callbacks();
    } else {
      require(args.length == 1 && args[0].equals("fallback"), "Unknown mode");
    }
    System.out.println("Prepared gap oracle passed, JNI scans " + PreparedGapMatchers.nativeScans());
  }
}
