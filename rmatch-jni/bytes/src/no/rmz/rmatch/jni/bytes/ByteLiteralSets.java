package no.rmz.rmatch.jni.bytes;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Experimental four-to-sixteen literal filter. No native state survives a call. */
public final class ByteLiteralSets {
  private static final AtomicLong SCANS = new AtomicLong();
  private static final int MAX = 16;
  private static final int STRIDE = 33;
  private static final int CAPACITY = 1024;

  private ByteLiteralSets() {}

  /**
   * Borrows the whole array. The caller must keep it unchanged for the lifetime
   * of this view, including callbacks and concurrent use. One unsigned byte is
   * one character. Offsets are byte indices. This does not decode UTF-8.
   */
  public static Buffer wrapLatin1(byte[] bytes) {
    return new Latin(Objects.requireNonNull(bytes));
  }

  /** Immutable snapshot for producers that reuse their input buffer. */
  public static Buffer copyLatin1(byte[] bytes) {
    return new Latin(bytes.clone());
  }

  /** Strict conversion. Reject any replacement characters introduced by encoding. */
  public static Buffer fromLatin1(String text) {
    byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
    if (!text.equals(new String(bytes, StandardCharsets.ISO_8859_1)))
      throw new IllegalArgumentException("Text contains non-Latin-1 characters");
    return new Latin(bytes);
  }

  private static final class Latin implements Buffer {
    final byte[] bytes;
    Latin(byte[] bytes) { this.bytes = bytes; }
    @Override public boolean hasCharAt(long i) { return i >= 0 && i < bytes.length; }
    @Override public char charAt(long i) {
      return (char) (bytes[(int) Objects.checkIndex(i, (long) bytes.length)] & 255);
    }
    @Override public String getString(long start, long end) {
      Objects.checkFromToIndex(start, end, (long) bytes.length);
      return new String(bytes, (int) start, (int) (end-start),
          StandardCharsets.ISO_8859_1);
    }
  }

  private static final AtomicLong COPIES = new AtomicLong();
  public static long copyCount() { return COPIES.get(); }
  public static long nativeScans() { return SCANS.get(); }

  /** Opt into JNI for this matcher only. Unsupported searches use the ordinary matcher. */
  public static Matcher newSingleMatcher() {
    return create(false);
  }

  /** Opt into the same matcher with bounded region copies instead of critical array access. */
  public static Matcher newRegionMatcher() {
    return create(true);
  }

  private static Matcher create(boolean regions) {
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))
        ? new Single(regions) : RMatch.newSingleMatcher();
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
    static { System.loadLibrary("rmatch_bytes"); }
    static native long scanExact(byte[] text, int total, int stop, char[] plan, int count, int from, int[] results,
        boolean regions);
  }

  private static final class Single implements Matcher {
    private Matcher ordinary;
    private final char[] plan = new char[MAX * STRIDE];
    private final Action[] actions = new Action[MAX];
    private final String[] keys = new String[MAX];
    private int count;
    private boolean frozen;
    private boolean closed;
    private boolean regions;

    Single(boolean regions) { this.regions = regions; }
    private boolean rejected;
    private int registered;

    // Bare ASCII letters, digits and spaces are already literal and valid.
    // Parse those registrations only if a fallback is actually requested.
    private Matcher fallback() {
      if (ordinary == null) ordinary = RMatch.newSingleMatcher();
      try {
        while (registered < count) {
          ordinary.add(keys[registered], actions[registered]);
          registered++;
        }
      } catch (RegexpParserException ex) {
        throw new IllegalStateException("Core rejected a validated literal", ex);
      }
      return ordinary;
    }
    private int[] scratch;

    @Override public synchronized void add(String s, Action a) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      if (rejected || count == MAX || a == null || !literal(s) || Arrays.asList(keys).contains(s)) {
        rejected = true;
        fallback().add(s, a);
        return;
      }
      keys[count] = s;
      actions[count] = a;
      plan[count * STRIDE] = (char)s.length();
      s.getChars(0, s.length(), plan, count * STRIDE + 1);
      count++;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      if (rejected || count < 4 || !(input instanceof Latin view) || view.bytes.length < 4) {
        fallback().match(input);
        return;
      }
      int[] batch = scratch;
      if (batch == null) batch = new int[2 * CAPACITY];
      scratch = null; // A reentrant scan needs a distinct output array.
      try {
        int n = view.bytes.length;
        for (int from = 0; from < n - 3;) {
          long result = SetsKernel.scanExact(view.bytes, n, n - 3, plan, count, from, batch, regions);
          if (from == 0) SCANS.incrementAndGet();
          if (result < 0) {
            // This VM copied the whole input. Bound future copies to the search window.
            regions = true;
            COPIES.incrementAndGet();
          }
          int next = (int)((result & Long.MAX_VALUE) >>> 32), size = (int) result;
          if (next <= from || next > n - 3 || size < 0 || size > CAPACITY)
            throw new IllegalStateException("Invalid native result");
          for (int j = 0; j < size * 2; j += 256)
            report(input, batch, j, Math.min(size * 2, j + 256));
          from = next;
        }
      } finally {
        scratch = closed ? null : batch;
      }
    }

    // All bytes have been checked. No array loan survives into a callback.
    private void report(Buffer input, int[] batch, int j, int end) {
      for (; j < end; j += 2) {
        int start = batch[j], rule = batch[j + 1];
        actions[rule].performMatch(input, start, start + plan[rule * STRIDE]);
      }
    }

    @Override public synchronized void close() {
      if (!closed) {
        closed = true;
        scratch = null;
        if (ordinary != null) ordinary.close();
      }
    }
  }
}
