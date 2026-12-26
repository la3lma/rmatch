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
import no.rmz.rmatch.jni.tuples.TupleFields;

/** Compare the explicitly selected matcher with the ordinary Java route. */
public final class TupleOracle implements AutoCloseable {
  private static final boolean ON = Boolean.getBoolean("test.native");
  private static int scans, aborts, hits;
  private record Hit(int rule, long start, long end) {}
  private final Matcher matcher = ON ? TupleFields.newSingleMatcher() : RMatch.newSingleMatcher();
  private final List<Pattern> oracle = new ArrayList<>();
  private final Set<Hit> pending = new HashSet<>();
  private final RuntimeException abort = new IllegalArgumentException("intentional abort");
  private Buffer input;
  private int seen, stop;

  private static void check(boolean ok, String why) {
    if (!ok) throw new AssertionError(why + " at scan " + scans);
  }

  private TupleOracle(List<String> rules) throws Exception {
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
    long before = TupleFields.nativeScans();
    try {
      matcher.match(input);
      check(stop == 0 && pending.isEmpty(), "Missing events or swallowed abort");
    } catch (RuntimeException ex) {
      if (ex != abort || seen != stop) throw ex;
      aborts++;
    }
    boolean nativeExpected = ON && eligible && !custom && text.length() >= 16384;
    check(TupleFields.nativeScans() - before == (nativeExpected ? 1 : 0), "Wrong route");
    return seen;
  }

  private void test(String text) { scan(text, true, 0, false); }
  public void close() { matcher.close(); }

  public static void main(String[] args) throws Exception {
    List<String> rules = List.of(
        "ntpd\\[[0-9]+\\]:",
        "gmetad\\[[0-9]+\\]:",
        "xinetd\\[[0-9]+\\]:",
        "crond\\[[0-9]+\\]:",
        "sendmail\\[[0-9]+\\]:",
        "ib_sm\\.x\\[[0-9]+\\]:",
        "stratum [0-9]",
        "[0-9]{2}:[0-9]{2}:[0-9]{2}");
    String sample = "ntpd[19]: gmetad[42]: xinetd[1]: crond[0]: sendmail[99]:"
        + " ib_sm.x[00]: stratum 12 12:34:56:78:90";
    try (var t = new TupleOracle(rules)) {
      if (args.length > 0) {
        Path corpus = Path.of(args[0], "thunderbird-fields", "corpus.bin");
        check(t.scan(Files.readString(corpus), true, 0, false) == 4316, "Fixture count");
      }
      for (int n : new int[]{16383, 16384, 16385})
        t.test("!".repeat(n - sample.length()) + sample);
      String head = "界\ud83d\ude00\ud800!" + "ntpd[1]:".repeat(1023);
      for (int shift = -12; shift <= 12; shift++)
        t.test(head + "!".repeat(32768 + shift - head.length()) + "12:34:56:78 " + sample);
      StringBuilder aliases = new StringBuilder();
      for (int i = 0; i < sample.length(); i++) {
        char[] changed = sample.toCharArray();
        changed[i] ^= 256;
        aliases.append(changed).append('!');
      }
      t.test(aliases + "!".repeat(16384) + sample);
      t.test("1:23:45 ntpd[" + "9".repeat(65537) + "]: 01:02:0");
      t.scan(sample.repeat(220), true, 0, true);
    }

    List<String> fields = new ArrayList<>(List.of(
        "node[0-9]", "node[0-9]+/", "node[0-9]/", "xnode[0-9]+/"));
    String overlap = "xnode1/2/3/4/5/6/7 ".repeat(2600);
    String pair = "[0-9]{1}/[0-9]{1}";
    var tests = new ArrayList<>(fields);
    tests.add(1, pair);
    try (var t = new TupleOracle(tests)) {
      for (int at : new int[]{1, 1023, 1024, 1025, 4097}) t.scan(overlap, true, at, false);
      t.test(overlap);
    }

    for (int i = 0; i < 11; i++) fields.add("node" + i + "-[0-9]+/");
    String four = "[0-9]{4}-[0-9]{2}-[0-9]{3}-[0-9]{1}";
    String valid = "2026-12-345-6";
    var full = new ArrayList<>(fields);
    full.addFirst(four);
    try (var t = new TupleOracle(full)) {
      for (int n = 0; n <= valid.length(); n++)
        t.test(valid.substring(n) + " node10-22/" + "!".repeat(32768) + valid.substring(0, n));
    }
    full.add("more[0-9]+/");
    try (var t = new TupleOracle(full)) { t.scan(overlap + valid, false, 0, false); }
    for (var extras : List.of(List.of(four + "-[0-9]{2}"), List.of(pair, four),
        List.of("[0-9]{2}/[0-9]{2}:[0-9]{2}"), List.of("[0-9]{5}-[0-9]{2}"),
        List.of(pair, "miss[0-9]+"), List.of(pair, "node[0-9]"))) {
      var bad = new ArrayList<>(fields.subList(0, 4));
      bad.addAll(extras);
      try (var t = new TupleOracle(bad)) {
        t.scan(overlap + valid + "-12 12/34:56 12345-67 miss1", false, 0, false);
      }
    }
    System.out.printf("PASS tuples scans=%d hits=%d aborts=%d nativeScans=%d%n",
        scans, hits, aborts, TupleFields.nativeScans());
  }
}
