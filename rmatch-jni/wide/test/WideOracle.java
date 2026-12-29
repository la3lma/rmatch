import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.PatternFlag;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.jni.wide.WideMatchers;

/** Standalone differential checks. Run once per opt-in state in a fresh JVM. */
public final class WideOracle {
  private static final boolean ENABLED = Boolean.getBoolean("test.native");

  private static Matcher selectedMatcher() {
    return ENABLED ? WideMatchers.newSingleMatcher() : RMatch.newSingleMatcher();
  }

  private static final String NAME = "夏洛克·福尔摩斯";
  private static final String SPACED = "Шерлок Холмс";
  private static int scans, aborts, nested, callbacks;
  private static long expectedNative;

  private static void require(boolean condition, String reason) {
    if (!condition) throw new AssertionError(reason);
  }

  private static void checkRoute(boolean eligible) {
    if (eligible && ENABLED) expectedNative++;
    require(WideMatchers.nativeScans() == expectedNative,
        "Wrong route at scan " + scans + ", expected " + expectedNative
            + " native scans, observed " + WideMatchers.nativeScans());
  }

  /** Check every ordered half-open UTF-16 span against overlapping String.indexOf. */
  private static final class Literal implements Action, AutoCloseable {
    final Matcher ordinary = RMatch.newSingleMatcher();
    final Matcher addon = selectedMatcher();
    final String word;
    Buffer current;
    String text;
    int next;

    Literal(String word) throws Exception {
      this.word = word;
      ordinary.add(word, this);
      addon.add(word, this);
    }

    public void performMatch(Buffer buffer, long start, long end) {
      require(buffer == current && next >= 0 && start == next && end == start + word.length(),
          "Incorrect literal span for " + word);
      callbacks++;
      next = text.indexOf(word, next + 1);
    }

    void check(String value, boolean eligible) {
      text = value;
      current = RMatch.stringBuffer(value);
      for (Matcher matcher : new Matcher[]{ordinary, addon}) {
        next = value.indexOf(word);
        matcher.match(current);
        require(next == -1, "Missing match for " + word + " at " + next);
      }
      scans++;
      checkRoute(eligible);
    }

    public void close() {
      ordinary.close();
      addon.close();
    }
  }

  private static void edges(String word) throws Exception {
    int width = word.length();
    try (Literal literal = new Literal(word)) {
      literal.check("", false);
      literal.check(word.substring(1), false);
      literal.check("中" + "!".repeat(16382 - width) + word, false);
      literal.check("中" + "!".repeat(16383 - width) + word, true);
      literal.check("x".repeat(32768), false);
      literal.check("中" + "!".repeat(32768), true);
      literal.check("\ud800!\udc00\ud83d\ude00\u0000" + word + "!".repeat(33000) + word, true);
      literal.check("中" + word.repeat(16384 / width + 200), true);
      for (int shift = 0; shift < 64; shift++) {
        char[] chars = new char[49152 + width - 1 + shift];
        Arrays.fill(chars, '!');
        chars[0] = '界';
        for (int start : new int[]{65 + shift, 16384 - width + shift, 32768 - 31 + shift,
            chars.length - width}) {
          word.getChars(0, width, chars, start);
        }
        // Identical low bytes but each possible position differs in turn.
        for (int i = 0; i < width; i++) {
          int offset = 256 + (width + 1) * i;
          word.getChars(0, width, chars, offset);
          chars[offset + i] ^= 256;
        }
        literal.check(new String(chars), true);
      }
    }
  }

  private static void allWidths() throws Exception {
    SplittableRandom random = new SplittableRandom(0x57494445);
    String alphabet = "甲乙丙丁αβД京·A0９";
    for (int n = 4; n <= 32; n++) {
      StringBuilder builder = new StringBuilder("乙");
      for (int i = 1; i < n; i++) builder.append(alphabet.charAt(random.nextInt(alphabet.length())));
      String word = builder.toString();
      try (Literal literal = new Literal(word)) {
        char[] value = new char[65536 + n];
        for (int i = 0; i < value.length; i++) {
          value[i] = alphabet.charAt(random.nextInt(alphabet.length()));
        }
        for (int i = 0; i < 2500; i++) word.getChars(0, n, value, random.nextInt(65537));
        word.getChars(0, n, value, 0);
        word.getChars(0, n, value, 65536);
        literal.check(new String(value), true);
      }
    }
  }

  /** The inner call deliberately writes a different series of offsets to its batch. */
  private static final class Reentrant implements Action {
    final Matcher matcher;
    final RuntimeException abort = new IllegalArgumentException("intentional abort");
    final Buffer outer = RMatch.stringBuffer("甲".repeat(32771));
    final Buffer inner = RMatch.stringBuffer("界" + "甲甲甲甲!".repeat(4000));
    int count, stoppedAt, inside;
    boolean nest;

    Reentrant(Matcher matcher) { this.matcher = matcher; }

    public void performMatch(Buffer buffer, long start, long end) {
      callbacks++;
      require(end == start + 4, "Wrong end");
      if (buffer == inner) {
        require(start == 1 + 5L * inside++, "Wrong nested offset");
        if (inside == 513 && nest) throw abort;
        return;
      }
      require(buffer == outer && start == count++, "Wrong outer offset");
      if (count == stoppedAt) throw abort;
      if (count == 3 && nest) {
        try {
          matcher.match(inner);
          throw new AssertionError("Swallowed nested abort");
        } catch (RuntimeException ex) {
          if (ex != abort || inside != 513) throw ex;
          aborts++;
        }
        inside = 0;
        nest = false;
        matcher.match(inner);
        require(inside == 4000, "Nested matches lost");
        nested += 2;
      }
    }

    void run() {
      for (int stop : new int[]{1, 511, 512, 513, 1024, 16384, 16385, 32768, 0}) {
        stoppedAt = stop;
        count = 0;
        nest = stop == 0;
        try {
          matcher.match(outer);
          require(stop == 0 && count == 32768, "Missing overlap or swallowed abort");
        } catch (RuntimeException ex) {
          if (ex != abort || count != stop) throw ex;
          aborts++;
        }
      }
    }
  }

  private static void reentrant() throws Exception {
    for (boolean active : new boolean[]{false, true}) {
      try (Matcher m = active ? selectedMatcher() : RMatch.newSingleMatcher()) {
        Reentrant action = new Reentrant(m);
        m.add("甲甲甲甲", action);
        action.run();
        if (active) {
          scans += 11;
          if (ENABLED) expectedNative += 11;
          checkRoute(false);
        }
      }
    }
  }

  private static List<String> fallback(Matcher m, Buffer b, boolean flags, String... rules)
      throws Exception {
    List<String> events = new ArrayList<>();
    try (m) {
      for (String rule : rules) {
        m.add(rule, flags ? Set.of(PatternFlag.CASE_INSENSITIVE) : Set.of(), (input, s, e) -> {
          require(input == b, "Replaced buffer");
          events.add(rule + "/" + s + "/" + e);
          callbacks++;
        });
      }
      m.match(b);
    }
    events.sort(null);
    return events;
  }

  private static void delegated(Buffer b, boolean flags, String... rules) throws Exception {
    List<String> direct = fallback(RMatch.newSingleMatcher(), b, flags, rules);
    List<String> selected = fallback(selectedMatcher(), b, flags, rules);
    require(!direct.isEmpty() && direct.equals(selected), "Wrong fallback for " + Arrays.toString(rules));
    scans++;
    checkRoute(false);
  }

  private static void spacedNames() throws Exception {
    require(WideMatchers.supports(SPACED), "Internal ASCII space");
    for (String word : List.of("Ж  Ж", "Ш".repeat(30) + " Х")) {
      require(WideMatchers.supports(word), "Unexpected width rejection");
      try (Literal literal = new Literal(word)) {
        literal.check(word + "!".repeat(16384 - 2 * word.length()) + word, true);
      }
    }
    for (String rule : List.of("Ж Ж", "Ш".repeat(31) + " Х", "Sherlock Holmes",
        " " + SPACED, SPACED + " ", "Шерлок\tХолмс", "Шерлок\u00a0Холмс",
        "Шерлок\u3000Холмс", "Шерлок.Холмс", "(?i)" + SPACED)) {
      require(!WideMatchers.supports(rule), "Unexpected eligibility for " + rule);
    }
    edges(SPACED);
    String near = "Шерлок\tХолмс!Шерлок\u00a0Холмс!Шерлок  Холмс!Шерлок\u3000Холмс!";
    String text = SPACED + near + "!".repeat(20000) + SPACED;
    try (Literal literal = new Literal(SPACED)) {
      literal.check(text, true);
      // The only wide characters fall between samples, so Java must still find the name.
      literal.check("!" + SPACED + "!".repeat(16383 - SPACED.length()), false);
    }
    try (Literal literal = new Literal("Ж Ж Ж")) {
      literal.check("Ж ".repeat(9000) + "Ж", true); // overlapping starts across batches
    }
    Buffer input = RMatch.stringBuffer(text);
    delegated(input, true, SPACED);
    delegated(input, false, SPACED, "Шерлок");
    delegated(input, false, "Шерлок\tХолмс");
    delegated(input, false, "Шерлок\u00a0Холмс");
  }

  private static void fallbackCases() throws Exception {
    String text = NAME + "甲甲甲甲甲甲甲甲".repeat(5) + "ABcd夏Abcd夏abcdeéＡ😀京" + "!".repeat(20000);
    Buffer b = RMatch.stringBuffer(text);
    delegated(b, false, "夏洛克");
    delegated(b, false, "甲".repeat(33));
    delegated(b, false, "abcde");
    delegated(b, false, "夏.克·福尔摩斯");
    delegated(b, true, "abcd夏");
    delegated(b, false, NAME, "甲甲甲甲");
    delegated(b, false, "Ａ😀京");
    delegated(new Buffer() {
      public boolean hasCharAt(long position) { return b.hasCharAt(position); }
      public char charAt(long position) { return b.charAt(position); }
    }, false, NAME);
    try (Matcher m = selectedMatcher()) {
      int[] hits = {0};
      try {
        m.add("[", (input, s, e) -> { throw new AssertionError("Invalid rule accepted"); });
        throw new AssertionError("Missing parse error");
      } catch (RegexpParserException expected) {
        // A failed registration must leave the next valid rule usable.
      }
      m.add(NAME, (input, s, e) -> hits[0]++);
      m.match(b);
      require(hits[0] == 1, "Registration after parse failure");
      scans++;
      checkRoute(true);
      try {
        m.add(NAME, (input, s, e) -> {});
        throw new AssertionError("Late registration accepted");
      } catch (IllegalStateException expected) {
        // The native scan also freezes the rule set.
      }
    }
  }

  private static void crossWindow() throws Exception {
    try (Literal probe = new Literal(NAME)) {
      int boundary = 32 * 16_384;
      for (int shift : new int[]{-7, -1, 0, 1, 7}) {
        char[] input = new char[boundary * 2 + 48];
        Arrays.fill(input, '春');
        for (int pos : new int[]{5, boundary + shift, boundary + 24, boundary * 2 + shift}) {
          NAME.getChars(0, NAME.length(), input, pos);
        }
        probe.check(new String(input), true);
      }
      String almostFull = NAME.repeat(511);
      probe.check(almostFull + "春".repeat(16384 - almostFull.length()) + NAME.repeat(3), true);
    }
    try (Matcher m = selectedMatcher()) {
      int[] seen = {0};
      m.add(NAME, (b, a, z) -> {
        if (++seen[0] != 1) return;
        Thread t = new Thread(m::close);
        t.start();
        try { t.join(2000); } catch (InterruptedException e) { throw new AssertionError(e); }
        require(!t.isAlive(), "close blocked on callback");
      });
      m.match(RMatch.stringBuffer(NAME.repeat(3000)));
      require(seen[0] == 3000, "Lost hits during close");
      checkRoute(true);
      try {
        m.match(RMatch.stringBuffer(NAME));
        throw new AssertionError("Scan after close");
      } catch (IllegalStateException expected) {
        // Closed.
      }
    }
  }

  public static void main(String[] args) throws Exception {
    for (String word : new String[]{NAME, "甲甲甲甲", "北京北京", "АБВГД", "αβγδ·A1", "東京９駅",
        "A·B中", "가나다라".repeat(8)}) edges(word);
    allWidths();
    spacedNames();
    crossWindow();
    reentrant();
    fallbackCases();
    require(WideMatchers.copyCount() == 0, "Unexpected copy on the test VM");
    System.out.printf("PASS wide scans=%d aborts=%d nested=%d callbacks=%d nativeScans=%d%n",
        scans, aborts, nested, callbacks, WideMatchers.nativeScans());
  }
}
