import static java.nio.charset.StandardCharsets.ISO_8859_1;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.tuples.ByteAnchoredFields;

/** Lookahead finds overlapping spans. Each callback must consume one distinct hit. */
public final class ByteAnchoredOracle implements AutoCloseable {
  private record Hit(int rule, long start, long end) {}
  private static final String SAMPLE = "C:J00-U11\0R42-M5-NA-C:J13-U04 R03-M7-N9-I:J77-U12"
      + "\u00ffI:J99-U00 core.123\r2007-11-25-07.08.09.123456 iar a9A04Fff dear Bb000099 KERNEL INFO ";
  private static final String MANY = SAMPLE.repeat(420);
  private static long scans, expected, hits;
  private static class Frame {
    final HashSet<Hit> left = new HashSet<>();
    final RuntimeException abort = new IllegalStateException("stop");
    Buffer input;
    int count, stop;
  }
  private final Matcher matcher;
  private final List<Pattern> patterns = new ArrayList<>();
  private Frame current;

  private ByteAnchoredOracle(boolean region, List<String> rules) throws Exception {
    matcher = region ? ByteAnchoredFields.newRegionMatcher() : ByteAnchoredFields.newSingleMatcher();
    for (String rule : rules) {
      int id = patterns.size();
      patterns.add(Pattern.compile("(?=(" + rule + "))"));
      matcher.add(rule, (b, s, e) -> {
        var f = current;
        var hit = new Hit(id, s, e);
        if (b != f.input || !f.left.remove(hit)) throw new AssertionError("Unexpected " + hit);
        hits++;
        if (++f.count == f.stop) throw f.abort;
        if (f.stop == -1 && f.count == 32) {
          scan(MANY, true, 1025);
          scan(SAMPLE, true, 0);
        }
      });
    }
  }

  private void scan(String text, boolean eligible, int stop) {
    Frame outer = current, f = current = new Frame();
    f.stop = stop;
    for (int id = 0; id < patterns.size(); id++) {
      var m = patterns.get(id).matcher(text);
      while (m.find()) f.left.add(new Hit(id, m.start(1), m.end(1)));
    }
    byte[] data = text.getBytes(ISO_8859_1);
    if (stop == -2) f.input = RMatch.stringBuffer(text);
    else if (++scans % 2 == 0) {
      f.input = ByteAnchoredFields.copyLatin1(data);
      Arrays.fill(data, (byte)0);
    } else f.input = ByteAnchoredFields.wrapLatin1(data);
    if (eligible && data.length >= 4) expected++;
    try {
      matcher.match(f.input);
      if (!f.left.isEmpty() || stop > 0) throw new AssertionError("Missing hit or exception");
    } catch (RuntimeException ex) {
      if (ex != f.abort || f.count != stop) throw ex;
    } finally {
      current = outer;
    }
    if (ByteAnchoredFields.nativeScans() != expected) throw new AssertionError("Dispatch " + scans);
  }

  public void close() { matcher.close(); }

  public static void main(String[] args) throws Exception {
    for (boolean region : new boolean[]{false, true}) {
      var rules = new ArrayList<>(List.of(
          "core\\.[0-9]+\\r",
          "R[0-9]{2}-M[0-9]-N[0-9A-F]-[CI]:J[0-9]{2}-U[0-9]{2}",
          "C:J[0-9]{2}-U[0-9]{2}",
          "I:J[0-9]{2}-U[0-9]{2}",
          "[0-9]{4}-[0-9]{2}-[0-9]{2}-[0-9]{2}\\.[0-9]{2}\\.[0-9]{2}\\.[0-9]{6}",
          "iar [0-9a-fA-F]{8}",
          "dear [0-9a-fA-F]{8}",
          " KERNEL [A-Z]+[ ]"));
      var random = new java.util.Random(26);
      for (int pass = 0; pass < 6; pass++) {
        if (pass > 0) java.util.Collections.shuffle(rules, random);
        try (var t = new ByteAnchoredOracle(region, rules)) {
          for (int n = 0; n <= SAMPLE.length(); n++) t.scan(SAMPLE.substring(0, n), true, 0);
          t.scan("core.\r core.9\n KERNEL Test iar 1234567g dear abc\u0080efab "
              + "R00-M9-Na-C:J22-U88 X:J99-U91 I:J01-U0\u00b1 \u00e3ore.1\r", true, 0);
          for (int n = -32; n <= 16; n++)
            t.scan("!".repeat(8192+n) + SAMPLE.substring(10), true, 0);
          if (pass > 0) continue;
          for (int n : new int[]{1, 63, 64, 65, 4096, 65537}) {
            String digits = "9".repeat(n), letters = "Z".repeat(n);
            t.scan("!".repeat(8191) + "core." + digits + "\rcore." + digits + "!", true, 0);
            t.scan(" KERNEL " + letters + " KERNEL " + letters, true, 0);
          }
          t.scan(SAMPLE, false, -2);
          for (int stop : new int[]{1, 1023, 1024, 1025, 4097, -1, 0}) t.scan(MANY, true, stop);
        }
      }
      rules.add("extra[0-9]");
      try (var t = new ByteAnchoredOracle(region, rules)) { t.scan(SAMPLE + "extra7", false, 0); }
      rules.subList(3, 9).clear();
      try (var t = new ByteAnchoredOracle(region, rules)) { t.scan(SAMPLE, false, 0); }
    }
    System.out.printf("PASS byte anchored hits=%d nativeScans=%d%n", hits, expected);
  }
}
