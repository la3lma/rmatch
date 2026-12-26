import no.rmz.rmatch.jni.structures.KeywordMatchers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.structures.IdentifierMatchers;

/** Compare the ordinary and optional factories in separate JVMs. */
public final class IdentifierOracle implements AutoCloseable {
  private static final boolean ENABLED = Boolean.getBoolean("test.native");

  private static Matcher selectedMatcher() {
    return ENABLED ? IdentifierMatchers.newSingleMatcher() : RMatch.newSingleMatcher();
  }

  private static final String WIDE = "界\ud800!\udc00\ud83d\ude00";
  private static final String LONGEST = "a".repeat(32);
  private static int scans, aborts;

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static String line(int rule, long start, long end) {
    return rule + ":" + start + ":" + end + "\n";
  }

  private static final class Frame {
    final List<String> events = new ArrayList<>();
    final RuntimeException abort = new IllegalArgumentException("intentional abort");
    Buffer buffer;
    int stop;
    String inner;
  }

  private final Matcher matcher;
  private final boolean keywords;
  private final List<String> words = new ArrayList<>();
  private Frame current;

  private IdentifierOracle(List<String> rules) throws Exception {
    this(rules, false);
  }

  private IdentifierOracle(List<String> rules, boolean keywords) throws Exception {
    this.keywords = keywords;
    matcher = keywords && ENABLED ? KeywordMatchers.newSingleMatcher() : selectedMatcher();
    for (String word : rules) register(word, word);
  }

  private Action register(String expression, String literal) throws Exception {
    words.add(literal);
    int id = words.size();
    Action action = (buffer, start, end) -> {
      Frame f = current;
      check(buffer == f.buffer && start >= 0 && end - start == literal.length(), "Wrong input or length");
      f.events.add(line(id, start, end));
      if (f.events.size() == f.stop) throw f.abort;
      if (f.events.size() == 2 && f.inner != null) {
        scan(f.inner, true, 1025, null, false);
        verify(f.inner, true);
      }
    };
    matcher.add(expression, action);
    return action;
  }

  public void close() { matcher.close(); }

  private List<String> scan(String text, boolean eligible, int stop, String inner, boolean custom) {
    Frame saved = current, f = current = new Frame();
    f.buffer = custom ? new Buffer() {
      public boolean hasCharAt(long p) { return p >= 0 && p < text.length(); }
      public char charAt(long p) { return text.charAt(Math.toIntExact(p)); }
    } : RMatch.stringBuffer(text);
    f.stop = stop;
    f.inner = inner;
    long before = calls();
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
    long delta = calls() - before;
    int expected = ENABLED && eligible ? (inner == null ? 1 : 3) : 0;
    check(delta == expected, "Scan " + scans + " expected native count " + expected + " got " + delta);
    Collections.sort(f.events);
    return f.events;
  }

  private void verify(String text, boolean eligible) { verify(text, eligible, null, false); }

  private void verify(String text, boolean eligible, String inner, boolean custom) {
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < words.size(); i++) {
      String word = words.get(i);
      for (int at = text.indexOf(word); at >= 0; at = text.indexOf(word, at + 1))
        expected.add(line(i + 1, at, at + word.length()));
    }
    Collections.sort(expected);
    var actual = scan(text, eligible, 0, inner, custom);
    for (int i = 0; i < Math.min(expected.size(), actual.size()); i++)
      if (!expected.get(i).equals(actual.get(i)))
        throw new AssertionError("Expected " + expected.get(i) + "got " + actual.get(i));
    check(expected.size() == actual.size(), "Expected " + expected.size() + " got " + actual.size());
  }

  private static void fixture(Path dir) throws Exception {
    List<String> rules = new ArrayList<>();
    for (String row : Files.readAllLines(dir.resolve("patterns.tsv"))) {
      String[] fields = row.split("\t", 2);
      check(Integer.parseInt(fields[0]) == rules.size() + 1, "Wrong rule ID");
      rules.add(fields[1]);
    }
    check(rules.size() == 512, "Wrong rule count");
    String text = Files.readString(dir.resolve("corpus.bin"));
    check(text.length() == 524131, "Wrong fixture length");
    try (var test = new IdentifierOracle(rules)) {
      var events = test.scan(text, true, 0, null, false);
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (String event : events) digest.update(event.getBytes(StandardCharsets.US_ASCII));
      String actual = HexFormat.of().formatHex(digest.digest());
      check(events.size() == 17142 && actual.equals(
          "c34cd09aba951316d11d2cb4c9cb03d908513f4006c2cd82c9a42c6ccd734d05"),
          "Rust events=" + events.size() + " hash=" + actual);
      System.out.printf("rust-identifiers hits=%d hash=%s%n", events.size(), actual);
    }
  }

  private static List<String> rules(int count) {
    List<String> result = new ArrayList<>(List.of("A_09", "aaab", "aab1", "ab12", "_xyz", "____", "1234"));
    for (int length = 4; length <= 32; length++) result.add(LONGEST.substring(0, length));
    while (result.size() < count) result.add("Node_" + result.size() + "_z");
    Collections.shuffle(result, new Random(8192));
    return result;
  }

  private long calls() {
    return keywords ? KeywordMatchers.nativeScans() : IdentifierMatchers.nativeScans();
  }

  private static void keywords() throws Exception {
    List<String> keys = new ArrayList<>(List.of("if", "iff", "a0", "a0x", "ifX", "A7", "_8"));
    for (int i = 2; i <= 16; i++) keys.add("a".repeat(i));
    String tail = "iffifX!a0xA7_8a0if";
    String text = WIDE + "!".repeat(16384) + tail;
    try (var test = new IdentifierOracle(keys, true)) {
      test.verify(text, true);
      test.verify("!".repeat(17000) + tail, false);
      String island = "!".repeat(8080) + "界" + "!".repeat(9000) + tail;
      test.verify(island, true);
      test.verify(island, true);
      test.verify("!".repeat(33000) + tail + "界", true);
      test.verify("x".repeat(16384) + tail, false);
      test.verify(island, true);
      test.verify("!".repeat(8080) + "é" + "!".repeat(9000) + tail, false);
      test.verify(text, false, null, true);
      String dense = WIDE + "a".repeat(1200) + text;
      for (int n : new int[]{1, 6143, 6144, 6145}) test.scan(dense, true, n, null, false);
      test.verify(dense, true, WIDE + tail.repeat(1000), false);
      for (int n : new int[]{-2, -1, 0, 1}) {
        test.verify(WIDE + "!".repeat(8192-WIDE.length()+n) + tail + text, true);
      }
    }
    while (keys.size() < 96) keys.add("if_" + keys.size());
    try (var test = new IdentifierOracle(keys, true)) {
      test.verify(text + String.join("!", keys), true);
    }
    keys.add("one_more");
    try (var test = new IdentifierOracle(keys, true)) { test.verify(text + "one_more", false); }
    check(KeywordMatchers.copyCount() == 0, "Unexpected keyword VM copies");
    System.out.printf("PASS keywords enabled=%s nativeScans=%d%n", ENABLED, KeywordMatchers.nativeScans());
  }

  public static void main(String[] args) throws Exception {
    keywords();
    if (args.length > 0) fixture(Path.of(args[0]).resolve("rust-identifiers"));
    var words = rules(128);
    String tail = "A_09aaab12_xyz1234";
    String sample = WIDE + "!".repeat(16384) + tail;
    try (var test = new IdentifierOracle(words)) {
      test.verify("", false);
      test.verify("!".repeat(16384) + tail, false);
      test.verify("é".repeat(16384) + tail, false);
      test.verify(sample, false, null, true);
      test.verify("!".repeat(8192) + "界" + "!".repeat(8191 - tail.length()) + tail, true);
      for (int n = 16383; n <= 16385; n++)
        test.verify(WIDE + "!".repeat(n - WIDE.length() - tail.length()) + tail, n >= 16384);
      StringBuilder aliases = new StringBuilder(WIDE);
      for (String word : words) {
        for (int j = 0; j < word.length(); j++) {
          char[] chars = word.toCharArray();
          chars[j] ^= 256;
          aliases.append(chars).append('!');
        }
      }
      test.verify(aliases + sample + "a_09A_09\ud800aaab12\udc00____", true);
      // Leave one output slot before a start with 29 hits across a chunk boundary.
      String head = WIDE + "A_09!".repeat(1023);
      for (int boundary : new int[]{8192, 16384})
        for (int offset : new int[]{-31, -8, -1, 0, 1})
          test.verify(head + "!".repeat(boundary + offset - head.length()) + LONGEST
              + "!".repeat(8300) + tail, true);
      String dense = WIDE + "a".repeat(120) + "!".repeat(16384) + tail;
      for (int stop : new int[]{1, 1023, 1024, 1025}) test.scan(dense, true, stop, null, false);
      test.verify(dense, true, WIDE + "A_09!".repeat(3500), false);
      test.verify(dense, true);
    }
    for (int count : new int[]{127, 1024, 1025}) {
      var other = rules(count);
      try (var test = new IdentifierOracle(other)) {
        test.verify(sample + String.join("!", other), count == 1024);
      }
    }
    try (var test = new IdentifierOracle(words)) {
      Action extra = test.register("A_09", "A_09");
      test.matcher.add("A_09", extra);
      test.verify(sample, false);
    }
    for (String bad : List.of("ABC", "X".repeat(33), "πabc", "A BC", "foo[0-9]")) {
      try (var test = new IdentifierOracle(words)) {
        // This text contains exactly one expansion of the unsupported character class.
        String literal = bad.equals("foo[0-9]") ? "foo7" : bad;
        test.register(bad, literal);
        test.verify(sample + "!" + literal, false);
      }
    }
    check(IdentifierMatchers.copyCount() == 0, "Unexpected VM copies");
    System.out.printf("PASS identifiers enabled=%s scans=%d aborts=%d nativeScans=%d copies=%d%n",
        ENABLED, scans, aborts, IdentifierMatchers.nativeScans(), IdentifierMatchers.copyCount());
  }
}
