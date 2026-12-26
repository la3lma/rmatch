import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.structures.StructureMatchers;

/** Compare the ordinary and optional factories in separate JVMs. */
public final class StructureOracle implements AutoCloseable {
  private static final boolean ENABLED = Boolean.getBoolean("test.native");

  private static Matcher selectedMatcher() {
    return ENABLED ? StructureMatchers.newSingleMatcher() : RMatch.newSingleMatcher();
  }

  private static final String WIDE = "界\ud800!\udc00\ud83d\ude00";
  private static final String EXAMPLES = "fn _Ab9( mod m0:: use _:: let mut = let mut _9 = "
      + "struct Z_9 enum a trait AX impl _9 for pub const _Q9: pub static A: "
      + "std::core::crate::self::super::_9::go( assert!( assert_eq!( assert_ne!( panic!( ._0() ::z(";
  private static int scans, aborts;

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static String line(int id, long start, long end) {
    return id + ":" + start + ":" + end + "\n";
  }

  private static final class Frame {
    final List<String> events = new ArrayList<>();
    final RuntimeException abort = new IllegalArgumentException("intentional abort");
    Buffer buffer;
    int shift, stop;
    String inner;
  }

  private final Matcher matcher = selectedMatcher();
  private final List<Pattern> oracle = new ArrayList<>();
  private Frame current;

  private Action register(String rule) throws Exception {
    oracle.add(Pattern.compile(rule));
    int id = oracle.size();
    Action action = (buffer, start, end) -> {
      Frame f = current;
      check(buffer == f.buffer && start >= f.shift && end > start, "Invalid callback");
      f.events.add(line(id, start - f.shift, end - f.shift));
      if (f.events.size() == f.stop) throw f.abort;
      if (f.events.size() == 3 && f.inner != null) {
        scan(f.inner, 1, 0, 1025, null);
        verify(f.inner, 1);
      }
    };
    matcher.add(rule, action);
    return action;
  }

  private StructureOracle(List<String> rules) throws Exception {
    for (String rule : rules) register(rule);
  }

  public void close() { matcher.close(); }

  // Route -1 is for unmodified fixtures where the sampling policy can miss wide characters.
  private List<String> scan(String text, int route, int shift, int stop, String inner) {
    Frame saved = current, f = current = new Frame();
    f.buffer = RMatch.stringBuffer(text);
    f.shift = shift;
    f.stop = stop;
    f.inner = inner;
    long before = StructureMatchers.nativeScans();
    scans++;
    try {
      matcher.match(f.buffer);
      check(stop == 0, "Swallowed abort");
    } catch (RuntimeException ex) {
      if (ex != f.abort || f.events.size() != stop) throw ex;
      aborts++;
    } finally {
      current = saved;
    }
    long delta = StructureMatchers.nativeScans() - before;
    if (!ENABLED || route >= 0) {
      int expected = ENABLED ? route + (inner == null ? 0 : 2) : 0;
      check(delta == expected, "Native scans " + delta + " expected " + expected + " at scan " + scans);
    }
    Collections.sort(f.events);
    return f.events;
  }

  private void verify(String text, int route) { verify(text, route, null); }

  private void verify(String text, int route, String inner) {
    var expected = new ArrayList<String>();
    for (int i = 0; i < oracle.size(); i++) {
      // Each rule admits just one end per start. Restart one unit later to retain overlaps.
      var m = oracle.get(i).matcher(text);
      for (int p = 0; m.find(p); p = m.start() + 1)
        expected.add(line(i + 1, m.start(), m.end()));
    }
    Collections.sort(expected);
    var actual = scan(text, route, 0, 0, inner);
    for (int i = 0; i < Math.min(expected.size(), actual.size()); i++)
      if (!actual.get(i).equals(expected.get(i)))
        throw new AssertionError("Expected " + expected.get(i) + "got " + actual.get(i));
    check(expected.size() == actual.size(), "Expected " + expected.size() + " got " + actual.size());
  }

  private static List<String> fixture(Path dir, int count, String hash) throws Exception {
    List<String> rules = new ArrayList<>();
    for (String row : Files.readAllLines(dir.resolve("patterns.tsv"))) {
      String[] fields = row.split("\t", 2);
      check(Integer.parseInt(fields[0]) == rules.size() + 1, "Unexpected rule ID");
      rules.add(fields[1]); // Trailing spaces are significant.
    }
    check(rules.size() == 10, "Wrong rule count");
    String raw = Files.readString(dir.resolve("corpus.bin"));
    try (var test = new StructureOracle(rules)) {
      for (String prefix : List.of("", "界")) {
        long before = StructureMatchers.nativeScans();
        var events = test.scan(prefix + raw, prefix.isEmpty() ? -1 : 1, prefix.length(), 0, null);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String event : events) digest.update(event.getBytes(StandardCharsets.US_ASCII));
        String actual = HexFormat.of().formatHex(digest.digest());
        check(events.size() == count && actual.equals(hash), dir + " events=" + events.size() + " " + actual);
        System.out.printf("%s shift=%d hits=%d hash=%s nativeScans=%d%n", dir.getFileName(),
            prefix.length(), count, actual, StructureMatchers.nativeScans() - before);
      }
    }
    return rules;
  }

  public static void main(String[] args) throws Exception {
    var rules = List.of(
        "fn [A-Za-z_][A-Za-z0-9_]*\\(",
        "(mod|use) [a-z_][a-z0-9_]*::",
        "let (mut )?[a-z_][a-z0-9_]* =",
        "(struct|enum|trait) [A-Za-z][A-Za-z0-9_]* ",
        "impl [A-Za-z_][A-Za-z0-9_]* for ",
        "pub (const|static) [A-Z_][A-Z0-9_]*:",
        "(std|core|crate|self|super)::[a-z_][a-z0-9_]*::",
        "(assert|assert_eq|assert_ne|panic)!\\(",
        "\\.([a-z_][a-z0-9_]*)\\(\\)",
        "::[a-z_][a-z0-9_]*\\(");
    if (args.length > 0) {
      Path data = Path.of(args[0]);
      check(rules.equals(fixture(data.resolve("rust-structure"), 7282,
          "a7cf4a9905db8411fb1af9fc4b081380a5c5325b954c31239afdd9d74a0f2804")), "Rule drift");
      check(rules.equals(fixture(data.resolve("rust-structure-full"), 66643,
          "d5ecf19660fc46ccada2f78695719d29a61102d8a259b6411ecc70b127a2535a")), "Rule drift");
    }

    String dense = WIDE + "std::core::go( .x() let mut = ".repeat(1150);
    try (var test = new StructureOracle(rules)) {
      test.verify(EXAMPLES.repeat(100), 0);
      test.verify("é" + EXAMPLES.repeat(100), 0);
      for (int n : new int[]{16383, 16384, 16385})
        test.verify(WIDE + "!".repeat(n - WIDE.length() - EXAMPLES.length()) + EXAMPLES, n < 16384 ? 0 : 1);
      StringBuilder bad = new StringBuilder(WIDE);
      for (String token : EXAMPLES.split("(?<=\\() |(?<=:) |(?<=\\)) ")) {
        for (int j = 0; j < token.length(); j++) {
          char[] alias = token.toCharArray();
          alias[j] ^= 256;
          bad.append(alias).append('!');
        }
      }
      test.verify(bad + "!".repeat(16384) + "fn 0( mod A:: use aB:: let X = let mut A = "
          + "struct _ enum 0 trait _1 impl 9 for pub const Aa: pub static a: std::Ab:: .A() ::B( "
          + "FN x( panic! ( fn \ud800( ::\udc00( .\ud83d\ude00() let mut mut = :::mod(", 1);
      String id = "_".repeat(16941);
      test.verify(WIDE + "fn " + id + "( use " + id + ":: let mut " + id + " = struct A" + id
          + " impl " + id + " for pub static " + id + ": crate::" + id + "::go( ." + id
          + "() ::" + id + "( fn " + id + "!", 1);
      for (int boundary : new int[]{8192, 16384})
        for (int offset = -14; offset <= 1; offset++)
          test.verify(WIDE + "!".repeat(boundary + offset - WIDE.length())
              + "std::core::go( " + EXAMPLES.repeat(50), 1);
      for (int stop : new int[]{1, 1023, 1024, 1025}) test.scan(dense, 1, 0, stop, null);
      test.verify(dense, 1, WIDE + "fn _x( assert_eq!( ".repeat(1300));
      test.verify(dense, 1);
    }
    try (var test = new StructureOracle(rules)) {
      String last = rules.get(9);
      Action extra = test.register(last);
      test.matcher.add(last, extra);
      test.verify(dense, 0);
    }
    try (var test = new StructureOracle(rules)) {
      test.register("go[0-9]+!");
      test.verify(dense + "go129!", 0);
    }
    List<String> fanout = new ArrayList<>();
    for (int i = 0; i < 64; i++) fanout.add("a".repeat(28) + "X" + i + " [a-z_][a-z0-9_]*:");
    try (var test = new StructureOracle(fanout)) {
      test.verify(WIDE + "a".repeat(32769) + "X63 foo:", 1);
    }
    if (ENABLED) {
      Matcher active = selectedMatcher();
      int[] hits = {0};
      active.add("fn [a-z_][a-z0-9_]*:", (buffer, begin, end) -> {
        if (++hits[0] == 1) {
          Thread closer = new Thread(active::close);
          closer.start();
          try { closer.join(3000); } catch (InterruptedException e) { throw new AssertionError(e); }
          check(!closer.isAlive(), "close blocked in callback");
        }
      });
      active.match(RMatch.stringBuffer(WIDE + "fn a:".repeat(6000)));
      check(hits[0] == 6000, "Incomplete scan across close");
      try {
        active.match(RMatch.stringBuffer(WIDE));
        throw new AssertionError("Use after close");
      } catch (IllegalStateException expected) { /* closed */ }
    }
    check(StructureMatchers.copyCount() == 0, "Unexpected JNI string copies");
    System.out.printf("PASS structures enabled=%s scans=%d aborts=%d nativeScans=%d copies=%d%n",
        ENABLED, scans, aborts, StructureMatchers.nativeScans(), StructureMatchers.copyCount());
  }
}
