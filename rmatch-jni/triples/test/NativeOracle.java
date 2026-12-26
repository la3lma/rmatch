import java.util.Arrays;
import java.util.Set;
import java.util.SplittableRandom;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.PatternFlag;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.jni.NativeMatchers;

/**
 * Directed single-thread oracle. No warmup or benchmark code. Run in its own JVM.
 * Every eligible scan is checked against an independent overlapping UTF-16 search.
 */
public final class NativeOracle {
  private static final boolean ENABLED = Boolean.getBoolean("test.native");

  private static Matcher selectedMatcher() {
    return ENABLED ? NativeMatchers.newSingleMatcher() : RMatch.newSingleMatcher();
  }

  private static int scans, callbacks, aborts, nested;
  private static final String WIDE = "\u0301\uD83D\uDE00\uD800!\uDC00";
  private static final int LARGE = 600_013;

  static void require(boolean ok, String msg) {
    if (!ok) throw new AssertionError(msg);
  }

  interface Operation { void run() throws Exception; }

  static void illegal(Operation op) throws Exception {
    try {
      op.run();
      throw new AssertionError("Expected closed/frozen matcher");
    } catch (IllegalStateException expected) {
      // Expected.
    }
  }

  /** A changing slice with no public length, including poison text just outside the slice. */
  static final class Slice implements Buffer {
    private String value;
    void reset(String s) { value = "the" + s + "the"; }
    public boolean hasCharAt(long p) { return p >= 0 && p < value.length() - 6; }
    public char charAt(long p) {
      if (!hasCharAt(p)) throw new AssertionError("Outside slice");
      return value.charAt((int)p + 3);
    }
  }

  static final class Frame {
    final Buffer input;
    final String text;
    final int stop;
    final String inner;
    final RuntimeException signal = new IllegalArgumentException("intentional abort");
    int next, count;
    Frame(Buffer b, String text, int stop, String inner, String word) {
      this.input = b;
      this.text = text;
      this.stop = stop;
      this.inner = inner;
      next = text.indexOf(word);
    }
  }

  static final class Check implements Action {
    final Matcher m;
    final String word;
    Frame current;
    Check(Matcher m, String word) { this.m = m; this.word = word; }

    public void performMatch(Buffer b, long s, long e) {
      Frame f = current;
      if (b != f.input || f.next < 0 || s != f.next || e != s + 3) {
        throw new AssertionError(word + " expected start " + f.next + " got " + s + "," + e);
      }
      if ((f.count & 4095) == 0) require(word.equals(b.getString(s, e)), "text recovery");
      callbacks++;
      f.count++;
      f.next = f.text.indexOf(word, (int)s + 1);
      if (f.stop == f.count) throw f.signal;
      if (f.count == 5 && f.inner != null) {
        nested++;
        scan(RMatch.stringBuffer(f.inner), f.inner, 17, null);
        scan(RMatch.stringBuffer(f.inner), f.inner, 0, null);
      }
    }

    void scan(Buffer input, String text, int stop, String inner) {
      Frame saved = current;
      Frame f = current = new Frame(input, text, stop, inner, word);
      try {
        m.match(input);
        require(f.next == -1 && stop == 0, "missing callback or swallowed abort");
        scans++;
      } catch (RuntimeException ex) {
        if (ex != f.signal || f.count != stop) throw ex;
        aborts++;
      } finally {
        current = saved;
      }
    }

    void check(String text) { scan(RMatch.stringBuffer(text), text, 0, null); }
  }

  static void plant(char[] a, int start, String word) {
    word.getChars(0, 3, a, start);
  }

  static String edges(String word, int shift) {
    char[] a = new char[131_072 + shift];
    Arrays.fill(a, '!');
    a[0] = '\ufeff';
    for (int block : new int[]{128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536}) {
      plant(a, block - 3 + shift, word);
    }
    for (int p = 0; p < 3; p++) {
      int start = 5000 + p * 7;
      plant(a, start, word);
      a[start + p] += 256;  // near miss with identical low bytes
    }
    a[99_999] = '\u0000';
    a[100_000] = '\udcff';
    plant(a, 100_001, word);
    plant(a, a.length - 3, word);
    return new String(a);
  }

  static void literals(String word) throws Exception {
    try (Matcher m = selectedMatcher()) {
      Check c = new Check(m, word);
      m.add(word, c);
      String dense = WIDE + (word + "!").repeat(150_000) + word;
      long before = NativeMatchers.nativeScans();
      c.scan(RMatch.stringBuffer(dense), dense, 1, null);
      illegal(() -> m.add(word, c));  // frozen even after failed first scan
      String inner = WIDE + "~~~~".repeat(64) + (word + "???").repeat(100_000);
      c.scan(RMatch.stringBuffer(dense), dense, 0, inner);
      if (ENABLED && word.equals("the")) {
        require(NativeMatchers.nativeScans() > before, "native path not exercised");
      }
      for (int stop : new int[]{2, 31, 32, 33, 255, 256, 257, 1024, 4097, 150001}) {
        c.scan(RMatch.stringBuffer(dense), dense, stop, null);
      }
      c.check(dense);
      c.check(WIDE + "!".repeat(LARGE));
      if (word.equals("the")) {
        // Many empty loans, high-byte aliases, partial vector tails and
        // matches on both sides of the maximum loans per JNI call.
        for (int at : new int[]{16384, 16446, 16447, 16635, 16636, 1048575, 1048576}) {
          String prefix = "\u0100" + "!".repeat(at - 1);
          c.check(prefix + word + "!".repeat(509) + word);
          c.check(prefix + "\u0174he" + "!".repeat(509) + word);
        }
      }
      c.check(word + word + "\u0000" + "x".repeat(LARGE) + word); // compact
      c.check(word + "x".repeat(LARGE) + '\u0100' + word);       // late non-Latin-1
      c.check("\u0100" + "x".repeat(LARGE) + word);
      c.check("\u0100" + word + "x".repeat(LARGE));
      for (int i = 0; i < 64; i++) c.check(edges(word, i));
      for (int i : new int[]{0, 1, 2, 3, 4, 7, 8, 15, 16, 31, 32, 33, 63, 64,
                            65, 127, 128, 255, 256, 257, 65535, 65536, 65537}) {
        String s = (WIDE + word.repeat(21846)).substring(0, i);
        c.check(s);
        c.check((word + WIDE).substring(0, Math.min(3, i)));
      }
      if (word.equals("aaa")) c.check("\u0100" + "a".repeat(LARGE)); // every start, all lanes
      if (word.equals("aba")) c.check("\u0100" + "ab".repeat(LARGE / 2) + "a");
      SplittableRandom rnd = new SplittableRandom(0x726d61746368L);
      for (int round = 0; round < 6; round++) {
        char[] a = new char[100_009 + round];
        Arrays.fill(a, ' ');
        for (int i = 0; i < 10_000; i++) plant(a, rnd.nextInt(a.length - 2), word);
        a[0] = '\u4e00';
        c.check(new String(a));
      }
      Slice slice = new Slice();
      before = NativeMatchers.nativeScans();
      for (String value : new String[]{WIDE + word + "x".repeat(65_536) + word, "abc", word + "!" + word, ""}) {
        slice.reset(value);
        c.scan(slice, value, 0, null);
      }
      require(NativeMatchers.nativeScans() == before, "custom buffer dispatched to native path");
      c.check(dense);
    }
  }

  static final class EqualAction implements Action {
    int count;
    public void performMatch(Buffer b, long s, long e) {
      require("the".equals(b.getString(s,e)), "bad multi-action match");
      count++;
    }
    @Override public boolean equals(Object other) { return other instanceof EqualAction; }
    @Override public int hashCode() { return 1; }
  }

  static void fallback() throws Exception {
    String s = WIDE + "x".repeat(LARGE) + "!theTHE!cat!the!tQe!";
    Buffer text = RMatch.stringBuffer(s);
    EqualAction a = new EqualAction(), b = new EqualAction();
    try (Matcher m = selectedMatcher()) {
      m.add("the", a);
      m.add("the", a);
      m.add("the", b);
      m.match(text);
      require(a.count == 2 && b.count == 2, "action identity lost");
    }
    long before = NativeMatchers.nativeScans();
    try (Matcher m = selectedMatcher()) {
      int[] counts = new int[2];
      m.add("the", (buf, start, end) -> counts[0]++);
      m.add("cat", (buf, start, end) -> counts[1]++);
      m.match(text);
      require(counts[0] == 2 && counts[1] == 1, "multiple patterns");
    }
    for (boolean flags : new boolean[]{false, true}) {
      try (Matcher m = selectedMatcher()) {
        int[] count = new int[1];
        Action action = (buf, start, end) -> count[0]++;
        if (flags) m.add("the", Set.of(PatternFlag.CASE_INSENSITIVE), action);
        else m.add("t.e", action);
        m.match(text);
        require(count[0] == 3, "flag or metacharacter error");
      }
    }
    require(NativeMatchers.nativeScans() == before, "unsupported rule dispatched to native path");

    Matcher m = selectedMatcher();
    try {
      try {
        m.add("[", a);
        throw new AssertionError("expected parser error");
      } catch (RegexpParserException expected) {
        // Failed registration may not corrupt subsequent valid registration.
      }
      m.add("the", a);
      m.match(RMatch.stringBuffer(""));
      illegal(() -> m.add("the", a));
      m.match(text);
      require(a.count == 4, "bad registration after parser error");
    } finally {
      m.close();
    }
    m.close();
    illegal(() -> m.match(text));
    illegal(() -> m.add("the", a));
  }

  private static void closeFromCallback() throws Exception {
    Matcher m = selectedMatcher();
    Buffer input = RMatch.stringBuffer(WIDE + "the!".repeat(6000));
    int[] seen = {0};
    m.add("the", (b, start, end) -> {
      if (++seen[0] == 6001) {
        Thread closer = new Thread(m::close);
        closer.start();
        try {
          closer.join(5000);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new AssertionError(interrupted);
        }
        require(!closer.isAlive(), "close blocked behind a callback");
      }
    });
    m.match(input);
    m.match(input);
    require(seen[0] == 12000, "active scan lost its batch");
    illegal(() -> m.match(input));
  }

  public static void main(String[] args) throws Exception {
    for (String word : new String[]{"the","aba","aaa","aab","aBB"}) literals(word);
    fallback();
    if (ENABLED) closeFromCallback();
    if (!ENABLED) {
      require(NativeMatchers.nativeScans() == 0, "native scanner ran without opt-in");
    }
    System.out.printf("PASS completed=%d aborts=%d nested=%d callbacks=%d nativeScans=%d%n",
        scans, aborts, nested, callbacks, NativeMatchers.nativeScans());
  }
}
