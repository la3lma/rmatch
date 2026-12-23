package no.rmz.rmatch.impls;

import java.util.Arrays;
import java.util.Random;
import java.util.function.Consumer;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** Differential oracle for dense, sparse and bursty exact triples. No timing or process controls. */
public final class DenseSafety {
  private static final int MIN = 65536;

  private DenseSafety() {}

  private static final class Check {
    // This exact IllegalArgumentException uses Object.equals, so a replacement will fail.
    private final IllegalArgumentException abort = new IllegalArgumentException("deliberate");
    private int[] expected;
    private Buffer current;
    private int stopAt;
    private int position;
    private final int actionCount;
    private int full, aborts, callbacks;

    private Check(int actionCount) {
      this.actionCount = actionCount;
    }

    private void callback(int action, Buffer buffer, long start, long end) {
      if (buffer != current || start + 3 != end || position / actionCount >= expected.length
          || expected[position / actionCount] != start || position % actionCount != action) {
        throw new AssertionError("event " + position + " had action " + action + " at " + start);
      }
      if (++position == stopAt) throw abort;
    }

    private void test(String word, String value, Consumer<RegexStringBuffer> scan) {
      int[] starts = new int[value.length()];
      int hits = 0;
      for (int i = 0; i + 2 < value.length(); ++i) {
        if (value.charAt(i) == word.charAt(0)
            && value.charAt(i + 1) == word.charAt(1)
            && value.charAt(i + 2) == word.charAt(2)) {
          starts[hits++] = i;
        }
      }
      expected = Arrays.copyOf(starts, hits);
      RegexStringBuffer buf = new RegexStringBuffer(value);
      current = buf;
      if (hits >= 7) {
        stopAt = 7 * actionCount;
        position = 0;
        try {
          scan.accept(buf);
          throw new AssertionError("abort was swallowed");
        } catch (IllegalArgumentException ex) {
          if (!abort.equals(ex) || position != stopAt) throw new AssertionError("incorrect abort", ex);
        }
        ++aborts;
      }
      position = stopAt = 0;
      scan.accept(buf);
      if (position != expected.length * actionCount) {
        throw new AssertionError(
            word + " emitted " + position + " events, wanted " + expected.length * actionCount);
      }
      ++full;
      callbacks += position;
    }
  }

  private static String sample(String word, int n, Random rng) {
    int size = MIN + n + 48 * rng.nextInt(4);
    char[] text = new char[size];
    Arrays.fill(text, '~');
    if (n % 2 == 1) {
      text[0] = '\ufeff';
      for (int j = size / 32; j < size; j += size / 32) {
        text[j] = word.charAt(0);
      }
    }
    int base = n < 4 ? 7 : 9130;
    for (int j = 0; j < 12; j++) {
      word.getChars(0, 3, text, base + j * 51);
    }
    for (int j = 1; j < 8; j++) {
      int x = base + 1111 + 47 * j;
      word.getChars(0, 3, text, x);
      text[x + j % 3] |= 0x8000;
    }
    for (int j = 0; j < 100; j++) {
      int x = rng.nextInt(base + 2000, size - 3);
      word.getChars(0, 3, text, x);
    }
    for (int j = 0; j < 512; j += 3) {
      word.getChars(0, 3, text, 20000 + j);
    }
    word.getChars(0, 3, text, size - 3);
    return new String(text);
  }

  // The original build has only the one-argument constructor. Keep the same
  // oracle usable with both JARs without accepting a class name from the caller.
  private static TripleSearch strategy(Regexp term, boolean pairs) {
    try {
      return TripleSearch.class.getDeclaredConstructor(Regexp.class, boolean.class)
          .newInstance(term, pairs);
    } catch (NoSuchMethodException originalBuild) {
      return new TripleSearch(term);
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError("Could not construct TripleSearch", failure);
    }
  }

  private static Check exercise(String word, boolean pairs, int count, Random rng) {
    RegexpImpl term = new RegexpImpl(word);
    Check check = new Check(count);
    for (int i = 0; i < count; i++) {
      int id = i;
      Action callback = (b, s, e) -> check.callback(id, b, s, e);
      term.add(callback);
      term.add(callback);
    }
    TripleSearch strategy = strategy(term, pairs);
    for (int n = 0; n < 9; ++n) {
      check.test(word, sample(word, n, rng), strategy);
    }
    check.test(word, "x~".repeat(MIN / 2) + word.substring(0, 2), strategy);
    check.test(word, word.repeat(MIN / 3 + 1), strategy);
    return check;
  }

  private static void run() {
    Random rng = new Random(20261223);
    int full = 0, aborts = 0, events = 0;
    for (boolean pairs : new boolean[] {false, true}) {
      for (String word : new String[] {"the", "aei", "aaa", "aba", "xxY", "Qzz", "A A", "12_"}) {
        for (int count : new int[] {1, 2}) {
          Check check = exercise(word, pairs, count, rng);
          full += check.full;
          aborts += check.aborts;
          events += check.callbacks;
        }
      }
    }
    System.out.printf(
        "PASS %s - %d scans, %d aborts and retries, %d callbacks%n",
        "TripleSearch", full, aborts, events);
  }

  public static void main(String[] types) {
    if (types.length == 0) {
      run();
    }
    for (String type : types) {
      if (!"TripleSearch".equals(type)) {
        throw new IllegalArgumentException("Expected TripleSearch");
      }
      run();
    }
  }
}
