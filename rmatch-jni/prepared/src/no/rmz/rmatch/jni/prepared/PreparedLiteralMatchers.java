package no.rmz.rmatch.jni.prepared;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Optional literal searches on immutable, reusable projections of Java strings. */
public final class PreparedLiteralMatchers {
  private static final AtomicLong SCANS = new AtomicLong();
  private static final AtomicLong COPIES = new AtomicLong();

  private PreparedLiteralMatchers() {}

  /** Searches that entered the native scanner, including any completed in Java. */
  public static long nativeScans() { return SCANS.get(); }

  /** Searches that finished in Java because the VM copied a borrowed array. */
  public static long copyCount() { return COPIES.get(); }

  /**
   * Retains the original text for callbacks. The first eligible scan prepares the
   * projection once, adding one byte per UTF-16 code unit. Share the immutable view
   * across matchers, even when the matchers run in different threads.
   */
  public static Buffer prepare(String text) {
    Objects.requireNonNull(text);
    if (text.length() < Kernel.WINDOW) return RMatch.stringBuffer(text);
    return new View(text);
  }

  /**
   * Opt in for a single three-character ASCII alphanumeric literal or a complete
   * family of upper/lower spellings of one ASCII word of length three to six.
   * Other registrations and unprepared buffers use the ordinary matcher.
   */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))
        ? new Single(ordinary) : ordinary;
  }

  private static final class View implements Buffer {
    final String text;
    private final Object lock = new Object();
    private volatile byte[] packed;

    View(String text) { this.text = text; }

    byte[] units() {
      byte[] current = packed;
      return current != null ? current : pack();
    }

    private byte[] pack() {
      synchronized (lock) {
        if (packed == null) {
          byte[] data = new byte[text.length()];
          Kernel.packV1(text, data);
          packed = data;
        }
        return packed;
      }
    }

    @Override public boolean hasCharAt(long i) { return i >= 0 && i < text.length(); }
    @Override public char charAt(long i) { return text.charAt(Math.toIntExact(i)); }
    @Override public String getString(long start, long stop) {
      return text.substring(Math.toIntExact(start), Math.toIntExact(stop));
    }
  }

  private static final class Single implements Matcher {
    private static final int CALLBACK_GROUP = 64;
    private final Matcher ordinary;
    private boolean frozen, rejected;
    private volatile boolean closed;
    private volatile int[] scratch;
    private byte[] exact, folded;
    private Action single;
    private Action[] spellings;
    private int size;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String rule, Action action) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      boolean accepted = false;
      try {
        ordinary.add(rule, action);
        accepted = true;
      } finally {
        // A failed registration can leave partial state in the ordinary matcher.
        if (!accepted) rejected = true;
      }
      if (!rejected && !register(rule, action)) rejected = true;
    }

    private boolean register(String rule, Action action) {
      if (rule == null || action == null) return false;
      int width = rule.length();
      if (width < 3 || width > 6) return false;
      if (size == 0) {
        if (width == 3) {
          exact = new byte[width];
          single = action;
        }
        folded = new byte[width];
        spellings = new Action[1 << width];
      } else if (folded == null || folded.length != width) {
        return false;
      }

      int slot = 0;
      boolean letters = true;
      for (int i = 0; i < width; i++) {
        int c = rule.charAt(i);
        int lower = c | 32;
        if (lower < 'a' || lower > 'z') {
          if (c < '0' || c > '9' || size != 0 || exact == null) return false;
          letters = false;
        }
        if (size == 0) {
          if (exact != null) exact[i] = (byte) c;
          folded[i] = (byte) lower;
        } else if (lower != folded[i]) {
          return false;
        }
        if ((c & 32) == 0) slot |= 1 << i;
      }
      if (!letters) folded = null;
      if (spellings[slot] != null) return false;
      spellings[slot] = action;
      size++;
      return true;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      boolean fold = size > 1;
      byte[] key = fold ? folded : exact;
      if (rejected || key == null || (fold && size != spellings.length)
          || !(input instanceof View view) || !Kernel.AVAILABLE) {
        ordinary.match(input);
        return;
      }

      int[] batch = scratch;
      // A callback can enter this matcher recursively.
      scratch = null;
      if (batch == null) batch = new int[fold ? 2 * Kernel.CAPACITY : Kernel.CAPACITY];
      try {
        byte[] units = view.units();
        int limit = units.length - key.length + 1;
        for (int from = 0; from < limit; ) {
          long result = Kernel.nextV1(units, key, fold, from, batch);
          if (from == 0) SCANS.incrementAndGet();
          if (result == -1) {
            COPIES.incrementAndGet();
            finish(view, key, fold, from, limit);
            return;
          }
          int next = (int) (result >>> 32);
          int count = (int) result;
          if (next <= from || next > limit || count < 0 || count > Kernel.CAPACITY) {
            throw new IllegalStateException("Invalid prepared scanner result");
          }
          // Keep the native batch large, but dispatch small groups while HotSpot warms up.
          for (int first = 0; first < count; first += CALLBACK_GROUP) {
            int end = Math.min(first + CALLBACK_GROUP, count);
            if (fold) emit(view, batch, first, end, spellings, key.length);
            else emitExact(view, batch, first, end, single);
          }
          from = next;
        }
      } finally {
        scratch = batch;
        if (closed) scratch = null;
      }
    }

    private static void emitExact(View view, int[] batch, int first, int count, Action action) {
      for (int i = first; i < count; i++) action.performMatch(view, batch[i], batch[i] + 3);
    }

    private static void emit(View view, int[] batch, int first, int count, Action[] actions, int width) {
      for (int j = 2 * first, end = 2 * count; j < end; j += 2) {
        int start = batch[j];
        actions[batch[j + 1]].performMatch(view, start, start + width);
      }
    }

    // Resume at the first unpublished start, including a possible overlap.
    private void finish(
        View view, byte[] key, boolean fold, int from, int limit) {
      int mask = fold ? 32 : 0;
      outer: for (int start = from; start < limit; start++) {
        int slot = 0;
        for (int j = 0; j < key.length; j++) {
          int c = view.text.charAt(start + j);
          if ((c | mask) != key[j]) continue outer;
          if (fold && (c & 32) == 0) slot |= 1 << j;
        }
        (fold ? spellings[slot] : single).performMatch(view, start, start + key.length);
      }
    }

    @Override public void close() {
      if (!closed) {
        closed = true;
        scratch = null;
        ordinary.close();
      }
    }
  }
}
