package no.rmz.rmatch.jni.tuples;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Numeric fields and one fixed-width decimal tuple on an exact Latin-1 byte view. */
public final class ByteTupleFields {
  private static final int MAX = 16, STRIDE = 68, CAPACITY = 1024;
  private static final AtomicLong SCANS = new AtomicLong();

  private ByteTupleFields() {}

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

  private static final class Kernel {
    static { System.loadLibrary("rmatch_byte_fields"); }
    static native long scan(byte[] input, char[] plan, int from, int[] batch, boolean regions);
  }

  private static final class Single implements Matcher {
    private final Matcher ordinary = RMatch.newSingleMatcher();
    private final String[] keys = new String[MAX];
    private final Action[] actions = new Action[MAX];
    // Each rule has 33 units for a length and prefix/template, then the
    // plus and separator flags followed by the suffix length and characters.
    private char[] plan = new char[MAX * STRIDE];
    private int count;
    private boolean tuple, rejected, frozen, regions;
    private volatile boolean closed;
    private volatile int[] scratch;

    Single(boolean regions) { this.regions = regions; }

    @Override public synchronized void add(String key, Action action) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      try {
        ordinary.add(key, action);
      } catch (RegexpParserException | RuntimeException failure) {
        rejected = true;
        throw failure;
      }
      if (rejected) return;
      if (count == MAX || action == null || Arrays.asList(keys).contains(key) || !encode(key)) {
        rejected = true;
        return;
      }
      actions[count] = action;
      keys[count++] = key;
    }

    private boolean encode(String key) {
      int at = count * STRIDE;
      TupleFields.Plan digits = TupleFields.parse(key);
      if (digits != null) {
        if (tuple || digits.length() < 4) return false;
        digits.addTo(plan, at);
        tuple = true;
        return true;
      }
      FieldSets.Field field = FieldSets.parse(key);
      if (field == null) return false;
      String left = field.left(), right = field.right();
      plan[at] = (char) left.length();
      left.getChars(0, left.length(), plan, at + 1);
      plan[at + 33] = (char) (field.plus() ? 1 : 0);
      plan[at + 34] = (char) (field.separator() ? 1 : 0);
      plan[at + 35] = (char) right.length();
      right.getChars(0, right.length(), plan, at + 36);
      return true;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      if (!frozen) {
        frozen = true;
        if (!rejected && tuple && count >= 5) plan = Arrays.copyOf(plan, count * STRIDE);
      }
      if (rejected || !tuple || count < 5 || !(input instanceof Latin view) || view.bytes.length < 4) {
        ordinary.match(input);
        return;
      }
      int[] batch = scratch;
      if (batch == null) batch = new int[3 * CAPACITY];
      scratch = null;
      try {
        for (int from = 0; from < view.bytes.length - 3;) {
          long result = Kernel.scan(view.bytes, plan, from, batch, regions);
          if (from == 0) SCANS.incrementAndGet();
          if (result < 0) {
            COPIES.incrementAndGet();
            regions = true;
          }
          int next = (int) ((result & Long.MAX_VALUE) >>> 32), size = (int) result;
          if (next <= from || next > view.bytes.length - 3 || size < 0 || size > CAPACITY)
            throw new IllegalStateException("Invalid native result");
          for (int j = 0; j < size * 3; j += 192)
            report(view, batch, j, Math.min(size * 3, j + 192));
          from = next;
        }
      } finally {
        scratch = batch;
        if (closed) scratch = null;
      }
    }

    private void report(Latin input, int[] batch, int first, int limit) {
      for (int i = first; i < limit; i += 3) {
        int start = batch[i], rule = batch[i + 1], length = batch[i + 2];
        if (length == 0) finishLongRun(input, rule, start);
        else actions[rule].performMatch(input, start, start + length);
      }
    }

    // The prefix and first 65 digits were checked before releasing the array.
    private void finishLongRun(Latin input, int rule, int start) {
      int at = rule * STRIDE;
      byte[] text = input.bytes;
      int pos = start + plan[at] + 65;
      while (pos < text.length && text[pos] >= '0' && text[pos] <= '9') ++pos;
      if (plan[at + 34] != 0) {
        if (pos == text.length || (text[pos] != ' ' && text[pos] != '\r')) return;
        ++pos;
      } else {
        int width = plan[at + 35];
        if (width > text.length - pos) return;
        for (int j = 0; j < width; ++j) if (text[pos++] != plan[at + 36 + j]) return;
      }
      actions[rule].performMatch(input, start, pos);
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
