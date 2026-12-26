import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.events.FieldSets;

/** Compare the explicitly selected matcher with the ordinary Java route. */
public final class FieldsOracle implements AutoCloseable {
  private static final boolean ON = Boolean.getBoolean("test.native");
  private static int scans, aborts, hits;
  private record Hit(int rule, long start, long end) {}
  private final Matcher matcher = ON ? FieldSets.newSingleMatcher() : RMatch.newSingleMatcher();
  private final List<Pattern> oracle = new ArrayList<>();
  private final Set<Hit> pending = new HashSet<>();
  private final RuntimeException abort = new IllegalArgumentException("intentional abort");
  private Buffer input;
  private int seen, stop;

  private static void check(boolean ok, String why) {
    if (!ok) throw new AssertionError(why + " at scan " + scans);
  }

  private FieldsOracle(List<String> rules) throws Exception {
    for (String rule : rules) {
      int id = oracle.size();
      oracle.add(Pattern.compile("(?=(" + rule + "))"));
      matcher.add(rule, (b, s, e) -> {
        Hit hit = new Hit(id, s, e);
        if (b != input || !pending.remove(hit)) throw new AssertionError("Unexpected " + hit);
        hits++;
        if (++seen == stop) throw abort;
      });
    }
  }

  private int scan(String text, boolean eligible, int at, boolean custom) {
    scans++;
    pending.clear();
    for (int id = 0; id < oracle.size(); id++) {
      var m = oracle.get(id).matcher(text);
      while (m.find()) check(pending.add(new Hit(id, m.start(1), m.end(1))), "Duplicate oracle");
    }
    seen = 0;
    stop = at;
    input = custom ? new Buffer() {
      public boolean hasCharAt(long p) { return p >= 0 && p < text.length(); }
      public char charAt(long p) { return text.charAt(Math.toIntExact(p)); }
    } : RMatch.stringBuffer(text);
    long before = FieldSets.nativeScans();
    try {
      matcher.match(input);
      check(stop == 0 && pending.isEmpty(), "Missing events or swallowed abort");
    } catch (RuntimeException ex) {
      if (ex != abort || seen != stop) throw ex;
      aborts++;
    }
    boolean nativeExpected = ON && eligible && !custom && text.length() >= 16384;
    check(FieldSets.nativeScans() - before == (nativeExpected ? 1 : 0), "Wrong route");
    return seen;
  }

  private void test(String text) { scan(text, true, 0, false); }
  public void close() { matcher.close(); }

  public static void main(String[] args) throws Exception {
    List<String> rules = List.of(
        "blk_-[0-9]+[ \\r]",
        "blk_[0-9]+[ \\r]",
        "size [0-9]+[ \\r]",
        "PacketResponder [0-9] for block",
        "subdir[0-9]+/",
        "part-[0-9]+\\.",
        " [A-Z]+ dfs\\.",
        "src: /[0-9]+\\.");
    String sample = "blk_-19\rblk_78 size 45 PacketResponder 3 for block subdir07/"
        + "part-89. WARN dfs.src: /35.";
    String dense = "blk_1 ".repeat(6400);
    try (var t = new FieldsOracle(rules)) {
      if (args.length > 0) {
        Path corpus = Path.of(args[0], "hdfs-fields", "corpus.bin");
        check(t.scan(Files.readString(corpus), true, 0, false) == 6045, "Fixture count");
      }
      for (int n : new int[]{16383, 16384, 16385})
        t.test("!".repeat(n - sample.length()) + sample);
      for (int shift = -12; shift <= 12; shift++) {
        String head = "界\ud83d\ude00\ud800!" + "blk_1 ".repeat(1023);
        t.test(head + "!".repeat(32768 + shift - head.length()) + sample + "blk_1 ");
      }
      StringBuilder aliases = new StringBuilder();
      for (int i = 0; i < sample.length(); i++) {
        char[] changed = sample.toCharArray();
        changed[i] ^= 256;
        aliases.append(changed).append('!');
      }
      t.test(aliases + "!".repeat(16384) + sample);
      for (char alias : new char[]{'\u0130', '\u0139', '\u0120', '\u010d', '\u0141'}) {
        t.test("!".repeat(32762) + "blk_12" + alias + "3 blk_" + alias + "7 "
            + " WARN" + alias + " dfs. blk_0\r" + sample);
      }
      t.test("blk_" + "8".repeat(65537) + "\r " + "X".repeat(33000) + " dfs."
          + "subdir" + "1".repeat(32769) + "!");
      t.scan(dense, true, 0, true);
      t.test(dense);
    }
    List<String> ties = new ArrayList<>(List.of(
        "blk_[0-9] ", "blk_[0-9]+ ", "blk_[0-9]+[ \\r]", "xblk_[0-9]+ "));
    String overlap = "xblk_1 ".repeat(5000);
    try (var t = new FieldsOracle(ties)) {
      for (int at : new int[]{1, 1023, 1024, 1025, 4097}) t.scan(overlap, true, at, false);
      t.test(overlap);
    }
    for (int i = 0; i < 12; i++) ties.add("node" + i + "-[0-9]+/");
    try (var t = new FieldsOracle(ties)) { t.test(overlap + "node11-00/"); }
    ties.add("more[0-9]+/");
    for (List<String> unsupported : List.of(ties, rules.subList(0, 3),
        List.of(rules.get(0), rules.get(1), rules.get(2), "abcd[0-9]+1"))) {
      try (var t = new FieldsOracle(unsupported)) { t.scan(dense, false, 0, false); }
    }
    System.out.printf("PASS fields scans=%d hits=%d aborts=%d nativeScans=%d%n",
        scans, hits, aborts, FieldSets.nativeScans());
  }
}
