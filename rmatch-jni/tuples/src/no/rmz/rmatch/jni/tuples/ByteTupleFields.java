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

/** Literal-anchored fields and decimal tuples on an exact Latin-1 byte view. */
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

  static final class Latin implements Buffer {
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
    return create(false, false);
  }

  /** Opt into the same matcher with bounded region copies instead of critical array access. */
  public static Matcher newRegionMatcher() {
    return create(true, false);
  }

  /**
   * Opt into prefix-anchored decimal and suffix-anchored uppercase runs on
   * the same exact byte view. Other rule shapes use the ordinary matcher.
   */
  public static Matcher newRunMatcher() {
    return create(false, true);
  }

  private static Matcher create(boolean regions, boolean runs) {
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))
        ? new Single(regions, runs) : RMatch.newSingleMatcher();
  }

  private static final class Kernel {
    static { System.loadLibrary("rmatch_byte_fields"); }
    static native long scan(byte[] input, char[] plan, int from, int[] batch, boolean regions);
  }

  private static final class RunKernel {
    static { System.loadLibrary("rmatch_run_fields"); }
    static native long scan(byte[] input, char[] plan, int from, int[] batch, boolean regions);
  }

  private static final class Single implements Matcher {
    private final Matcher ordinary = RMatch.newSingleMatcher();
    private final String[] keys = new String[MAX];
    private final Action[] actions = new Action[MAX];
    // Each rule has 33 units for a length and prefix/template, then the
    // run kind and separator flag, then the opposite literal and its length.
    private char[] plan = new char[MAX * STRIDE];
    private int count;
    private boolean tuple, rejected, frozen, regions;
    private volatile boolean closed;
    private volatile int[] scratch;

    private final boolean runs;
    private static final char REVERSE = 2;
    Single(boolean regions, boolean runs) {
      this.regions = regions;
      this.runs = runs;
    }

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
      if (runs && key.contains("[A-Z]+")) return encodeReverse(key, at);
      TupleFields.Plan digits = runs ? null : TupleFields.parse(key);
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

    // A disjoint left delimiter makes the maximal preceding run unique.
    // Store the right anchor first so the native scan only looks forward.
    private boolean encodeReverse(String key, int at) {
      if (key.length() > 134) return false;
      int p = key.indexOf("[A-Z]+");
      String left = FieldSets.literal(key.substring(0, p));
      String right = FieldSets.literal(key.substring(p + 6));
      if (left == null || right == null || right.length() < 4) return false;
      // An uppercase anchor could trigger a backward walk at every
      // position of a long uppercase run. Require a disjoint boundary.
      char first = right.charAt(0);
      if (first >= 'A' && first <= 'Z') return false;
      char last = left.charAt(left.length() - 1);
      if (last >= 'A' && last <= 'Z') return false;
      plan[at] = (char) right.length();
      right.getChars(0, right.length(), plan, at + 1);
      plan[at + 33] = REVERSE;
      plan[at + 35] = (char) left.length();
      left.getChars(0, left.length(), plan, at + 36);
      return true;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      if (!frozen) {
        frozen = true;
        if (!rejected && (tuple || runs) && count >= 5) plan = Arrays.copyOf(plan, count * STRIDE);
      }
      if (rejected || (!tuple && !runs) || count < 5 || !(input instanceof Latin view) || view.bytes.length < 4) {
        ordinary.match(input);
        return;
      }
      int[] batch = scratch;
      if (batch == null) batch = new int[3 * CAPACITY];
      scratch = null;
      try {
        for (int from = 0; from < view.bytes.length - 3;) {
          long result = runs
              ? RunKernel.scan(view.bytes, plan, from, batch, regions)
              : Kernel.scan(view.bytes, plan, from, batch, regions);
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

    // Unbounded work always follows release of the borrowed array.
    private void finishLongRun(Latin input, int rule, int start) {
      int at = rule * STRIDE;
      byte[] text = input.bytes;
      if (plan[at + 33] == REVERSE) {
        int end = start;
        while (end > 0 && text[end - 1] >= 'A' && text[end - 1] <= 'Z') --end;
        int width = plan[at + 35];
        if (end == start || end < width) return;
        int first = end - width;
        for (int j = 0; j < width; ++j) if (text[first + j] != plan[at + 36 + j]) return;
        actions[rule].performMatch(input, first, start + plan[at]);
        return;
      }
      // The forward prefix and first 65 digits were checked in native code.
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
