import static java.nio.charset.StandardCharsets.ISO_8859_1;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.tuples.ByteTupleFields;

/** Lookahead finds overlapping spans. Each callback must consume one distinct hit. */
public final class ByteTupleOracle implements AutoCloseable {
  private record Hit(int rule, long start, long end) {}
  private static final String SAMPLE = "xnode7/12/34/56 foo\u00ff\0node42/";
  private static final String MANY = SAMPLE.repeat(900);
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

  private ByteTupleOracle(boolean region, List<String> rules) throws Exception {
    this(region ? ByteTupleFields.newRegionMatcher() : ByteTupleFields.newSingleMatcher(), rules);
  }

  private ByteTupleOracle(Matcher matcher, List<String> rules) throws Exception {
    this.matcher = matcher;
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
      f.input = ByteTupleFields.copyLatin1(data);
      Arrays.fill(data, (byte)0);
    } else f.input = ByteTupleFields.wrapLatin1(data);
    if (eligible && data.length >= 4) expected++;
    try {
      matcher.match(f.input);
      if (!f.left.isEmpty() || stop > 0) throw new AssertionError("Missing hit or exception");
    } catch (RuntimeException ex) {
      if (ex != f.abort || f.count != stop) throw ex;
    } finally {
      current = outer;
    }
    if (ByteTupleFields.nativeScans() != expected) throw new AssertionError("Dispatch " + scans);
  }

  public void close() { matcher.close(); }

  private static void runs() throws Exception {
    var rules = List.of("node[0-9]", "node[0-9]+/", "blk_[0-9]+[ \\r]",
        " [A-Z]+ dfs\\.", "x [A-Z]+ dfs\\.", "note-[A-Z]+:end");
    // Two reverse rules share an anchor and overlap. The two node rules
    // also keep the nested scans in the callback above eligible.
    String sample = "x WARN dfs.\u00ffnode7/blk_42\rnote-Z:end";
    try (var t = new ByteTupleOracle(ByteTupleFields.newRunMatcher(), rules)) {
      t.scan(sample, false, -2);
      t.scan(" dfs.ABC dfs.x  dfs.x Aa dfs.x A\u00ffB dfs.note-:end\0note-A:en", true, 0);
      for (int shift = -6; shift <= 6; ++shift)
        t.scan("!".repeat(8192 - "x WARN".length() + shift) + sample, true, 0);
      t.scan("blk_" + "7".repeat(65537) + " x " + "Z".repeat(65537) + " dfs.", true, 0);
      String dense = sample.repeat(900);
      for (int stop : new int[]{1, 1023, 1024, 1025, 4097, -1, 0}) t.scan(dense, true, stop);
    }
    // Each ambiguous delimiter must disable native routing for the whole set.
    for (String rule : List.of("preA[A-Z]+:end", "pre-[A-Z]+ABCD")) {
      var unsupported = new ArrayList<>(rules);
      unsupported.add(rule);
      try (var t = new ByteTupleOracle(ByteTupleFields.newRunMatcher(), unsupported)) {
        t.scan("preABC:end pre-ZABCD " + sample, false, 0);
      }
    }
  }

  public static void main(String[] args) throws Exception {
    runs();
    for (boolean region : new boolean[]{false, true}) {
      var rules = new ArrayList<>(List.of("node[0-9]", "node[0-9]+/",
          "[0-9]{2}/[0-9]{2}", "node[0-9]/", "xnode[0-9]+/"));
      try (var t = new ByteTupleOracle(region, rules)) {
        for (int n = 0; n <= 5; n++) t.scan("12/34".substring(0, n), true, 0);
        for (int n = -10; n <= 10; n++) t.scan("!".repeat(8192+n) + SAMPLE, true, 0);
        String digits = "9".repeat(65537);
        t.scan("xnode" + digits + "/34 xnode" + digits, true, 0);
        t.scan(SAMPLE, false, -2);
        for (int stop : new int[]{1, 1023, 1024, 1025, 4097, -1, 0}) t.scan(MANY, true, stop);
      }
      var edge = new ArrayList<>(rules);
      String prefix = "a".repeat(32), suffix = "b".repeat(32);
      edge.add(prefix + "[0-9]+" + suffix);
      edge.add("pair[0-9]+[ \\r]");
      try (var t = new ByteTupleOracle(region, edge)) {
        for (int n : new int[]{1, 63, 64, 65, 4096}) {
          String digits = "1".repeat(n);
          t.scan("!".repeat(8191) + prefix + digits + suffix, true, 0);
          t.scan("pair" + digits + "\rpair" + digits + " pair" + digits + "!", true, 0);
        }
      }
      for (int n = 0; n < 11; n++) rules.add("item" + n + "-[0-9]+/");
      try (var t = new ByteTupleOracle(region, rules)) {
        t.scan("item10-123/" + SAMPLE, true, 0);
      }
      rules.add("node[0-9]");
      try (var t = new ByteTupleOracle(region, rules)) { t.scan(SAMPLE, false, 0); }
      rules.subList(5, rules.size()).clear();
      rules.set(2, "[0-9]{1}/[0-9]{1}");
      try (var t = new ByteTupleOracle(region, rules)) { t.scan(SAMPLE, false, 0); }
    }
    System.out.printf("PASS byte tuples hits=%d nativeScans=%d%n", hits, expected);
  }
}
