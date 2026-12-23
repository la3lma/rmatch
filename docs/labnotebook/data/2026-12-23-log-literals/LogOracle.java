import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;

// Standalone zero-dependency correctness check against exhaustive overlapping String.indexOf.
public final class LogOracle {
  private static final long SEED = 0x20261223L;
  private static final Random rnd = new Random(SEED);
  private static final String HEADS = "ABCDEF0123456789abcdefghijklmnopqrstu";
  private static final String ALPHABET = "abcdefghijklmno AB0abCMNL_123456";
  private static final String PAD = "~".repeat(65_536);
  private static final int[] COUNTS = {2, 3, 4, 5, 7, 8, 9, 10, 11, 12, 15, 16, 17, 23, 30, 31, 32};
  private static final int[] LENGTHS = {4, 5, 6, 7, 8, 9, 10, 12, 15, 16, 31, 32, 33, 62, 63, 64};
  private static final Comparator<Hit> ORDER =
      Comparator.comparingInt(Hit::id).thenComparingLong(Hit::start).thenComparingLong(Hit::end);

  private record Hit(int id, long start, long end) {}

  // A plain Buffer forces the general matcher on the very same registration set.
  private record Plain(String text) implements Buffer {
    public boolean hasCharAt(long pos) {
      return pos >= 0 && pos < text.length();
    }

    public char charAt(long pos) {
      return text.charAt(Math.toIntExact(pos));
    }
  }

  private final IllegalStateException stop = new IllegalStateException("intentional abort");
  private final List<Hit> seen = new ArrayList<>();
  private int sets, scans, slow, aborts, throwAt;
  private long hits;
  private Buffer current;

  private static List<Hit> expected(List<String> words, String text) {
    var out = new ArrayList<Hit>();
    for (int id = 0; id < words.size(); id++) {
      String word = words.get(id);
      for (int i = text.indexOf(word); i >= 0; i = text.indexOf(word, i + 1)) {
        out.add(new Hit(id, i, i + word.length()));
      }
    }
    return out;
  }

  private void verifyAbort(Matcher matcher, int expectedHits) {
    if (expectedHits == 0) throw new AssertionError("Empty abort trial");
    throwAt = 1 + rnd.nextInt(expectedHits);
    seen.clear();
    try {
      matcher.match(current);
      throw new AssertionError("Missing callback failure");
    } catch (IllegalStateException ex) {
      // The plain IllegalStateException we throw inherits identity equality from Object.
      if (!stop.equals(ex) || seen.size() != throwAt) throw new AssertionError("Wrong abort", ex);
    }
    throwAt = 0;
    aborts++;
  }

  private void scan(
      Matcher matcher, List<String> words, String text, boolean generic, boolean fail) {
    current = generic ? new Plain(text) : RMatch.stringBuffer(text);
    var want = expected(words, text);
    if (fail) verifyAbort(matcher, want.size());
    seen.clear();
    matcher.match(current);
    seen.sort(ORDER);
    if (!seen.equals(want)) {
      int j = 0;
      while (j < Math.min(seen.size(), want.size()) && seen.get(j).equals(want.get(j))) j++;
      throw new AssertionError(
          "set "
              + sets
              + " scan "
              + scans
              + " terms "
              + words
              + " divergence at "
              + j
              + " expected "
              + (j < want.size() ? want.get(j) : "end")
              + " got "
              + (j < seen.size() ? seen.get(j) : "end"));
    }
    hits += seen.size();
    scans++;
    if (generic) slow++;
  }

  private void verify(List<String> words, List<String> cases, boolean generic, boolean abort)
      throws Exception {
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (int i = 0; i < words.size(); i++) {
        int id = i;
        String word = words.get(id);
        Action action =
            (b, s, e) -> {
              if (b != current || e - s != word.length() || !b.getString(s, e).equals(word))
                throw new AssertionError("Wrong callback span");
              seen.add(new Hit(id, s, e));
              if (seen.size() == throwAt) throw stop;
            };
        matcher.add(word, action);
        matcher.add(word, action);
      }
      for (int i = 0; i < cases.size(); i++) {
        scan(matcher, words, cases.get(i), false, i == 0 && abort);
        if (i == 0 && generic) scan(matcher, words, cases.get(i), true, false);
      }
      sets++;
    }
  }

  private static String randomText(int length) {
    var b = new StringBuilder(length);
    for (int i = 0; i < length; i++) b.append(ALPHABET.charAt(rnd.nextInt(ALPHABET.length())));
    return b.toString();
  }

  private static List<String> generated(int n, int m, int trial) {
    Set<String> uniques = new LinkedHashSet<>();
    String repeated = (trial % 2 == 0 ? "a" : "ab").repeat(m).substring(0, m);
    uniques.add(repeated);
    if (n >= 3 && m < 64) uniques.add(repeated + "Q");
    for (int j = 0; uniques.size() < n; j++) {
      int len = m + rnd.nextInt(65 - m);
      var word = new StringBuilder().append(HEADS.charAt(j)).append(randomText(len - 1));
      if (trial % 3 == 0 || j < 3) {
        word.setCharAt(m - 2, 'a');
        word.setCharAt(m - 1, j % 2 == 0 ? 'a' : 'A');
      }
      uniques.add(word.toString());
    }
    var words = new ArrayList<>(uniques);
    if (trial % 2 == 0) words.add(repeated);
    if (trial % 3 == 0) words.add(words.get(n - 1));
    return words;
  }

  private void random(int n, int m, int trial) throws Exception {
    var words = generated(n, m, trial);
    var s = new StringBuilder(PAD);
    s.setLength(65_536);
    String punctuation = " !|.\t\r\n";
    for (int j = 0; j < 4096; j++)
      s.setCharAt(rnd.nextInt(s.length()), punctuation.charAt(rnd.nextInt(punctuation.length())));
    for (int i = 0; i < 192; i++) {
      String word = words.get(i % n);
      int start = i * 283 + rnd.nextInt(197);
      if (i % 7 == 0) word = word.substring(0, word.length() - 1);
      s.replace(start, start + word.length(), word);
    }
    String repeated = words.get(0);
    String chain = repeated.repeat(6);
    s.replace(0, chain.length(), chain);
    s.replace(57_344, 57_344 + chain.length(), chain);
    String last = words.get(n - 1);
    s.replace(s.length() - last.length(), s.length(), last);
    var variants = new ArrayList<String>();
    variants.add(s.toString());
    variants.add(s.substring(0, 65_535));
    variants.add("|" + s);
    // High bits, unpaired surrogates, NUL, and the low bits of valid ASCII terms.
    variants.add(
        "🐈\u0000\uD800x\uDFFF\u0161\u0161\uFFFF" + "x".repeat(rnd.nextInt(64)) + s + repeated);
    variants.add(PAD + ("aA".repeat(128)) + repeated.repeat(20) + "!" + String.join("!", words));
    if (trial % 12 == 0) variants.add(PAD.repeat(4) + s + last.substring(0, last.length() - 1));
    verify(words, variants, trial % 11 == 0, trial % 5 == 0);
  }

  private void verifyRepeatedPairs() throws Exception {
    var words =
        List.of(
            "aaab", "aaaa", "aaaaa", "baaa", "caaa", "dcaa", "ecAa", "ccaa", "ga_A", "za_a",
            "aaaa");
    verify(
        words,
        List.of(
            PAD + "aaaaaaabaa" + "a".repeat(4097) + "!" + PAD + "za_a",
            PAD,
            "aaaa🐈aaaaa\uFFFF\uDFFF" + "~".repeat(65_529) + "ecAa",
            PAD + "aaa"),
        true,
        true);
    var ten =
        List.of(
            "aaaaaaaaa",
            "aaaaaaaaab",
            "baaaaaaaa",
            "caaaaaaaA",
            "daaaaaaaa",
            "eaaaaaaaa",
            "faaaaaaaa",
            "gaaaaaaaa",
            "haaaaaaaa",
            "iaaaaaaaa",
            "aaaaaaaaa");
    var samples = new ArrayList<String>();
    for (int count :
        new int[] {
          1, 2, 3, 4, 5, 7, 8, 9, 15, 16, 17, 31, 32, 33, 63, 64, 65, 127, 128, 129, 4096
        }) {
      samples.add(PAD + "b" + "a".repeat(count + 8) + "b" + PAD + "iaaaaaaaa");
    }
    verify(ten, samples, true, true);
  }

  private void verifyCollisionsAndFallback() throws Exception {
    // A whole block of candidate pairs with no real matches, followed by real matches.
    var alias =
        List.of("abcd", "abcD", "abcDefgh", "cbcd", "decd", "dbcd", "dcCD", "xxcd", "zccD", "bcdD");
    verify(
        alias,
        List.of(
            "##cD".repeat(65_536) + String.join("", alias),
            "abcD" + PAD + "abcDefg",
            PAD + "abc\u0164ab\u0163Dab\u00E3dab\u0143d🐈abcDefgh",
            PAD + "abc"),
        true,
        true);
    // Exercise a short term, a long term, a non-ASCII term and highly shared initials.
    for (String special : List.of("a", "ab", "abc", "élan", "🐈猫😸", "a".repeat(65))) {
      var changed = new ArrayList<>(alias);
      changed.add(special);
      verify(
          changed,
          List.of(PAD + String.join("|", changed) + "aaaa", special + PAD + special),
          true,
          true);
    }
    var related =
        List.of(
            "alpha",
            "alphabet",
            "alphabetical",
            "alpine",
            "alto",
            "alchemist",
            "alkaline",
            "amber",
            "ambush",
            "append");
    verify(related, List.of(PAD + String.join("!", related), PAD + "alphabetical"), true, true);
  }

  public static void main(String[] args) throws Exception {
    var checker = new LogOracle();
    checker.verifyRepeatedPairs();
    checker.verifyCollisionsAndFallback();
    int trial = 0;
    for (int m : LENGTHS) for (int n : COUNTS) checker.random(n, m, trial++);
    if (checker.sets < 280 || checker.scans < 1400 || checker.hits < 250_000 || checker.aborts < 60)
      throw new AssertionError("Insufficient coverage");
    System.out.printf(
        "PASS seed=0x%x sets=%d completedScans=%d genericBuffers=%d exactCallbacks=%d"
            + " abortsAndRetries=%d%n",
        SEED, checker.sets, checker.scans, checker.slow, checker.hits, checker.aborts);
  }
}
