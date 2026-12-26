import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.jni.events.LiteralSets;

/** Compare the explicitly selected matcher with the ordinary Java route. */
public final class SetOracle {
  private static final boolean ENABLED = Boolean.getBoolean("test.native");
  private static final String WIDE = "界\ud83d\ude00\ud800!\udc00";
  private static int scans, hits, aborts, nested;

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private static final class Frame {
    final Buffer buffer;
    final BitSet[] pending;
    final RuntimeException abort = new IllegalArgumentException("intentional abort");
    int seen, total, stop;
    String inner;

    Frame(List<String> words, String text, Buffer buffer) {
      this.buffer = buffer;
      pending = new BitSet[words.size()];
      for (int id = 0; id < words.size(); id++) {
        String word = words.get(id);
        pending[id] = new BitSet();
        for (int p = text.indexOf(word); p >= 0; p = text.indexOf(word, p + 1)) {
          pending[id].set(p);
          total++;
        }
      }
    }
  }

  private static final class Trial implements AutoCloseable {
    final Matcher matcher = ENABLED ? LiteralSets.newSingleMatcher() : RMatch.newSingleMatcher();
    final List<String> words = new ArrayList<>();
    Frame frame;

    Trial(List<String> input, boolean duplicate) throws Exception {
      for (String word : input) {
        Action action = register(word);
        if (duplicate) {
          matcher.add(word, action); // Same action must be deduplicated.
          register(word);           // A different action must still fire.
        }
      }
    }

    Action register(String word) throws Exception {
      int id = words.size();
      words.add(word);
      Action action = (buffer, start, end) -> {
        Frame f = frame;
        int p = Math.toIntExact(start);
        check(buffer == f.buffer && end == start + word.length(), "Buffer or end");
        check(f.pending[id].get(p), "Wrong rule, start or repeated event");
        f.pending[id].clear(p);
        hits++;
        if (++f.seen == f.stop) throw f.abort;
        if (f.seen == 2 && f.inner != null) {
          nested += 2;
          scan(f.inner, 1, 1025, null, false);
          scan(f.inner, 1, 0, null, false);
        }
      };
      matcher.add(word, action);
      return action;
    }

    void test(String text, int expected) { scan(text, expected, 0, null, false); }

    void scan(String text, int expected, int stop, String inner, boolean custom) {
      Buffer input = custom ? new Buffer() {
        public boolean hasCharAt(long p) { return p >= 0 && p < text.length(); }
        public char charAt(long p) { return text.charAt(Math.toIntExact(p)); }
      } : RMatch.stringBuffer(text);
      Frame saved = frame;
      Frame f = frame = new Frame(words, text, input);
      f.stop = stop;
      f.inner = inner;
      long before = LiteralSets.nativeScans();
      scans++;
      try {
        matcher.match(input);
        check(stop == 0 && f.seen == f.total, "Missing match or swallowed abort");
      } catch (RuntimeException ex) {
        if (ex != f.abort || f.seen != stop) throw ex;
        aborts++;
      } finally {
        frame = saved;
      }
      // A duplicate registration may conservatively select ordinary Java.
      if (!ENABLED || expected >= 0) {
        int count = ENABLED ? expected + (inner == null ? 0 : 2) : 0;
        check(LiteralSets.nativeScans() - before == count, "Wrong dispatch at scan " + scans);
      }
    }

    public void close() { matcher.close(); }
  }

  public static void main(String[] args) throws Exception {
    List<String> words = new ArrayList<>(List.of("aaaa", "aaaaa", "aaaaaa", "HDFS 1234"));
    Collections.shuffle(words, new Random(512));
    String dense = WIDE + "a".repeat(19000) + "HDFS 1234";
    try (Trial t = new Trial(words, false)) {
      for (int stop : new int[]{1, 1023, 1024, 1025}) t.scan(dense, 1, stop, null, false);
      t.scan(dense, 1, 0, WIDE + "HDFS 1234!".repeat(2100), false);
      t.scan(dense, 0, 0, null, true);
      t.test("", 0);
      for (int n = 16383; n <= 16385; n++) {
        t.test("aaaaaa" + "!".repeat(n - 10) + "aaaa", n < 16384 ? 0 : 1);
      }
      // The first 345 a's give 342 + 341 + 340 hits. Three rules can match
      // the next start when there is only one slot left in the output batch.
      for (int shift = -10; shift <= 10; shift++) {
        String head = WIDE + "a".repeat(345);
        t.test(head + "!".repeat(8192 - head.length() + shift) + "aaaaaa"
            + "HDFS 1234!".repeat(1050) + "aaaaaa", 1);
      }
    }
    try (Trial t = new Trial(words, true)) { t.test(dense, -1); }
    List<String> full = new ArrayList<>(words);
    for (int i = 0; i < 12; i++) full.add("Node " + i + "x".repeat(i + 1));
    full.set(15, "Y".repeat(32));
    Collections.shuffle(full, new Random(8192));
    StringBuilder data = new StringBuilder(WIDE);
    for (String word : full) {
      for (int j = 0; j < word.length(); j++) {
        char[] alias = word.toCharArray();
        alias[j] ^= 256;
        data.append(alias).append('!');
      }
    }
    String text = data + String.join("!", full).repeat(140) + "abcZabc_!δabc!" + "Y".repeat(33);
    try (Trial t = new Trial(full, false)) { t.test(text, 1); }
    full.add("abcZ");
    for (List<String> other : List.of(words.subList(0, 3), full,
        List.of("aaaa", "aaaaa", "aaaaaa", "abc_"),
        List.of("aaaa", "aaaaa", "aaaaaa", "δabc"),
        List.of("aaaa", "aaaaa", "aaaaaa", "Y".repeat(33)),
        List.of("aaaa", "aaaaa", "aaaaaa", "abc"))) {
      try (Trial t = new Trial(other, false)) { t.test(text, 0); }
    }
    check(ENABLED == (LiteralSets.nativeScans() > 0), "Wrong factory route");
    System.out.printf("PASS sets scans=%d hits=%d aborts=%d nested=%d nativeScans=%d%n",
        scans, hits, aborts, nested, LiteralSets.nativeScans());
  }
}
