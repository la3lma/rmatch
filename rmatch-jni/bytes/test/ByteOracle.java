import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.bytes.ByteLiteralSets;

/** Compare the explicitly selected matcher with the ordinary Java route. */
public final class ByteOracle {
  private static final boolean ENABLED = Boolean.getBoolean("test.native");
  private static final String DENSE = "\0ÿ" + "a".repeat(8401) + "head0tail";
  private static int scans, expectedNative, delivered, aborts;

  private static void check(boolean ok, String why) {
    if (!ok) throw new AssertionError(why);
  }

  private static Buffer wrap(String text) {
    return ByteLiteralSets.wrapLatin1(text.getBytes(StandardCharsets.ISO_8859_1));
  }

  private static final class Frame {
    final Buffer input;
    final BitSet pending = new BitSet();
    final RuntimeException abort = new IllegalStateException("stop");
    final int stop;
    final boolean nested;
    int seen;

    Frame(List<String> rules, String text, Buffer input, int stop, boolean nested) {
      this.input = input;
      this.stop = stop;
      this.nested = nested;
      for (int i = 0; i < rules.size(); i++) {
        String key = rules.get(i);
        for (int p = text.indexOf(key); p >= 0; p = text.indexOf(key, p + 1)) {
          pending.set(p * rules.size() + i);
        }
      }
    }
  }

  private static final class Trial implements AutoCloseable {
    final Matcher matcher = !ENABLED ? RMatch.newSingleMatcher()
        : Boolean.getBoolean("test.regions") ? ByteLiteralSets.newRegionMatcher()
        : ByteLiteralSets.newSingleMatcher();
    final List<String> rules;
    Frame current;

    Trial(List<String> rules) throws Exception {
      this.rules = List.copyOf(rules);
      for (int i = 0; i < rules.size(); i++) {
        int id = i;
        String key = rules.get(i);
        matcher.add(key, (buffer, start, end) -> {
          Frame f = current;
          int bit = Math.toIntExact(start * this.rules.size() + id);
          check(buffer == f.input && f.pending.get(bit), "Wrong buffer, ID or start");
          check(end == start + key.length() && key.equals(buffer.getString(start, end)), "Span");
          f.pending.clear(bit);
          delivered++;
          if (++f.seen == f.stop) throw f.abort;
          if (f.nested && f.seen == 32) {
            scan(DENSE, wrap(DENSE), true, 1025, false);
            scan("head0tail", wrap("head0tail"), true, 0, false);
          }
        });
      }
    }

    void scan(String text, Buffer input, boolean eligible, int stop, boolean nested) {
      Frame previous = current;
      Frame f = current = new Frame(rules, text, input, stop, nested);
      scans++;
      if (eligible && ENABLED) expectedNative++;
      try {
        matcher.match(input);
        check(stop == 0 && f.pending.isEmpty(), "Missing abort or matches");
      } catch (RuntimeException ex) {
        if (ex != f.abort || f.seen != stop) throw ex;
        aborts++;
      } finally {
        current = previous;
      }
      check(ByteLiteralSets.nativeScans() == expectedNative, "Dispatch at scan " + scans);
    }

    void test(String text) { scan(text, wrap(text), text.length() >= 4, 0, false); }
    @Override public void close() { matcher.close(); }
  }

  public static void main(String[] args) throws Exception {
    byte[] all = new byte[256];
    for (int i = 0; i < all.length; i++) all[i] = (byte)i;
    String text = new String(all, StandardCharsets.ISO_8859_1);
    byte[] mutable = all.clone();
    Buffer snapshot = ByteLiteralSets.copyLatin1(mutable);
    Arrays.fill(mutable, (byte)0);
    for (Buffer buf : List.of(snapshot, ByteLiteralSets.wrapLatin1(all),
        ByteLiteralSets.fromLatin1(text))) {
      check(!buf.hasCharAt(-1) && !buf.hasCharAt(256) && !buf.hasCharAt(1L << 32), "Bounds");
      check(buf.getString(0, 256).equals(text), "Unsigned conversion");
      for (int i = 0; i < 256; i++) check(buf.hasCharAt(i) && buf.charAt(i) == i, "Octet");
    }
    for (String bad : List.of("\u0100", "head\u0130tail", "\ud800", "\udc00", "😀")) {
      try {
        ByteLiteralSets.fromLatin1(bad);
        throw new AssertionError("Accepted non-Latin-1 input");
      } catch (IllegalArgumentException expected) {
        // The caller must choose a different representation for wide text.
      }
    }

    List<String> base = List.of("aaaa", "aaaaa", "aaaaaa", "head0tail");
    try (Trial trial = new Trial(base)) {
      for (int n = 0; n <= 6; n++) trial.test("a".repeat(n));
      trial.test("headXtail\0head\0tailÿhead°tail");
      trial.scan(DENSE, ByteLiteralSets.fromLatin1(DENSE), true, 0, true);
      for (int stop : new int[]{1, 1023, 1024, 1025}) trial.scan(DENSE, wrap(DENSE), true, stop, false);
      trial.test(DENSE);
      String wide = "head\u0130tail\ud800aaaaa😀head0tail";
      trial.scan(wide, RMatch.stringBuffer(wide), false, 0, false);
      String prefix = "a".repeat(345);
      for (int offset : new int[]{8191, 8192, 8193, 32760, 32768}) {
        trial.test(prefix + "!".repeat(offset - prefix.length()) + "aaaaaa!head0tail");
      }
    }

    List<String> full = new ArrayList<>(base);
    for (int n = 5; n <= 16; n++) full.add("head" + "X".repeat(2 * n - 8) + "tail");
    StringBuilder data = new StringBuilder(text);
    for (String word : full) {
      for (int j = 0; j < word.length(); j++) {
        char[] alias = word.toCharArray();
        alias[j] ^= 0x80;
        data.append(alias).append('!');
      }
      data.append(word).append('!');
    }
    String corpus = data + "abc!abc_!X".repeat(10) + "head" + "X".repeat(24) + "tail";
    try (Trial trial = new Trial(full)) {
      byte[] bytes = corpus.getBytes(StandardCharsets.ISO_8859_1);
      Buffer copy = ByteLiteralSets.copyLatin1(bytes);
      Arrays.fill(bytes, (byte)'!');
      trial.scan(corpus, copy, true, 0, false);
      trial.test(corpus);
    }
    full.add("extra");
    for (List<String> fallback : List.of(base.subList(0, 3), full,
        List.of("aaaa", "abc", "head0tail", "abc_"))) {
      try (Trial trial = new Trial(fallback)) {
        trial.scan(corpus, wrap(corpus), false, 0, false);
      }
    }
    check(aborts == 5 && (expectedNative > 0) == ENABLED, "Abort count or route");
    System.out.printf("PASS bytes scans=%d hits=%d aborts=%d nativeScans=%d copies=%d%n",
        scans, delivered, aborts, expectedNative, ByteLiteralSets.copyCount());
  }
}
