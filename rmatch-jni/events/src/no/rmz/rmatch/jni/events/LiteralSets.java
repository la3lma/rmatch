package no.rmz.rmatch.jni.events;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Experimental four-to-sixteen literal filter. No native state survives a call. */
public final class LiteralSets {
  private static final AtomicLong SCANS = new AtomicLong();
  private static final int MAX = 16;
  private static final int STRIDE = 33;
  private static final int CAPACITY = 1024;

  private LiteralSets() {}

  private static final AtomicLong COPIES = new AtomicLong();
  public static long copyCount() { return COPIES.get(); }
  public static long nativeScans() { return SCANS.get(); }

  /** Opt into JNI for this matcher only. Unsupported searches use the ordinary matcher. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))
        ? new Single(ordinary) : ordinary;
  }

  private static boolean literal(String s) {
    if (s == null || s.length() < 4 || s.length() >= STRIDE) return false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
          || c >= '0' && c <= '9' || c == ' ')) return false;
    }
    return true;
  }

  public static boolean supports(List<String> patterns) {
    int n = patterns.size();
    if (n < 4 || n > MAX) return false;
    for (int i = 0; i < n; ++i) {
      String s = patterns.get(i);
      if (!literal(s)) return false;
      for (int j = 0; j < i; ++j) if (s.equals(patterns.get(j))) return false;
    }
    return true;
  }

  static final class SetsKernel {
    static { System.loadLibrary("rmatch_events"); }
    static native long scanBytes(byte[] text, int total, int stop, char[] plan, int count, int from, int[] results);
  }

  private static final class Single implements Matcher {
    private static final Class<?> STOCK = RMatch.stringBuffer("").getClass();
    private final Matcher ordinary;
    private final char[] plan = new char[MAX * STRIDE];
    private final Action[] actions = new Action[MAX];
    private final String[] keys = new String[MAX];
    private int count;
    private boolean frozen;
    private volatile boolean closed;
    private boolean rejected;
    private static final int WINDOW = 32768;
    private volatile int[] scratch;
    private volatile byte[] units;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String s, Action a) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      boolean ok = false;
      try {
        ordinary.add(s, a);
        ok = true;
      } finally {
        if (!ok) rejected = true;
      }
      if (rejected) return;
      if (count == MAX || a == null || !literal(s) || Arrays.asList(keys).contains(s)) {
        rejected = true;
        return;
      }
      keys[count] = s;
      actions[count] = a;
      plan[count * STRIDE] = (char)s.length();
      s.getChars(0, s.length(), plan, count * STRIDE + 1);
      count++;
    }

    // Deliberately project exactly one low byte per UTF-16 unit. Never decode this
    // as a charset. Every candidate must still pass the full String comparison.
    @SuppressWarnings("deprecation")
    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      if (rejected || count < 4 || input == null || input.getClass() != STOCK
          || !input.hasCharAt(16_383)) {
        ordinary.match(input);
        return;
      }
      int lo = 16_384;
      for (int hi = Integer.MAX_VALUE; lo < hi;) {
        int mid = lo + ((hi - lo) >>> 1);
        if (input.hasCharAt(mid)) lo = mid + 1;
        else hi = mid;
      }
      String text = input.getString(0, lo);
      int[] batch = scratch;
      if (batch == null) batch = new int[2 * CAPACITY];
      scratch = null;
      byte[] chars = units;
      units = null;
      if (chars == null) chars = new byte[WINDOW + STRIDE - 2];
      try {
        int limit = text.length() - 3;
        for (int offset = 0; offset < limit;) {
          int stop = Math.min(WINDOW, limit - offset);
          int copied = Math.min(text.length() - offset, chars.length);
          text.getBytes(offset, offset + copied, chars, 0);
          for (int from = 0; from < stop;) {
            long result = SetsKernel.scanBytes(chars, copied, stop, plan, count, from, batch);
            if (offset == 0 && from == 0) SCANS.incrementAndGet();
            if (result < 0) COPIES.incrementAndGet();
            int next = (int)((result & Long.MAX_VALUE) >>> 32), size = (int)result;
            if (next <= from || next > stop || size < 0 || size > CAPACITY) {
              throw new IllegalStateException("Invalid native result");
            }
            for (int j = 0; j < size * 2; j += 64)
              report(input, text, offset, batch, j, Math.min(size * 2, j + 64));
            from = next;
          }
          offset += stop;
        }
      } finally {
        scratch = batch;
        units = chars;
        if (closed) {
          scratch = null;
          units = null;
        }
      }
    }

    // Only projected endpoints have been checked. Middle positions and high
    // bytes may differ. Always check the full original string.
    // Isolate the frequent verification and delivery loop from window management.
    private void report(Buffer input, String text, int offset, int[] batch, int j, int end) {
      for (; j < end; j += 2) {
        int start = offset + batch[j], rule = batch[j + 1];
        if (text.startsWith(keys[rule], start)) actions[rule].performMatch(input, start, start + keys[rule].length());
      }
    }

    @Override public void close() {
      if (!closed) {
        closed = true;
        scratch = null;
        units = null;
        ordinary.close();
      }
    }
  }
}
