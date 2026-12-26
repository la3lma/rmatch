package no.rmz.rmatch.jni.tuples;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.jni.tuples.ByteTupleFields.Latin;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Anchored ASCII fields on an exact Latin-1 byte view. */
public final class ByteAnchoredFields {
  private static final int MAX = 8, STRIDE = 36, CAPACITY = 1024;
  private static final AtomicLong SCANS = new AtomicLong();

  private ByteAnchoredFields() {}

  /**
   * Borrows the whole array. The caller must keep it unchanged for the lifetime
   * of this view, including callbacks and concurrent use. One unsigned byte is
   * one character. Offsets are byte indices. This does not decode UTF-8.
   */
  public static Buffer wrapLatin1(byte[] bytes) {
    return ByteTupleFields.wrapLatin1(bytes);
  }

  /** Immutable snapshot for producers that reuse their input buffer. */
  public static Buffer copyLatin1(byte[] bytes) {
    return ByteTupleFields.copyLatin1(bytes);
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
    static { System.loadLibrary("rmatch_anchored_fields"); }
    static native long scan(byte[] input, char[] plan, int from, int[] batch, boolean regions);
  }

  private static final class Single implements Matcher {
    private final Matcher ordinary = RMatch.newSingleMatcher();
    private final String[] keys = new String[MAX];
    private final Action[] actions = new Action[MAX];
    // Each row stores width, anchor offset, group, 32 units and a run flag.
    private char[] plan = new char[MAX * STRIDE];
    private int count;
    private boolean rejected, frozen, regions;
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
      return Anchors.encode(key, plan, count * STRIDE);
    }

    private void freeze() {
      if (closed) throw new IllegalStateException("Matcher is closed");
      if (!frozen) {
        frozen = true;
        if (!rejected && count >= 4) {
          plan = Arrays.copyOf(plan, count * STRIDE);
          Anchors.group(plan);
        }
      }
    }

    @Override public synchronized void match(Buffer input) {
      freeze();
      if (rejected || count < 4 || !(input instanceof Latin view) || view.bytes.length < 4) {
        ordinary.match(input);
        return;
      }
      int[] batch = scratch;
      if (batch == null) batch = new int[3 * CAPACITY];
      scratch = null;
      try {
        scan(view, batch);
      } finally {
        scratch = closed ? null : batch;
      }
    }

    private void scan(Latin view, int[] batch) {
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
    }

    private void report(Latin input, int[] batch, int first, int limit) {
      for (int i = first; i < limit; i += 3) {
        int start = batch[i], rule = batch[i + 1], length = batch[i + 2];
        if (length == 0) finishLongRun(input, rule, start);
        else actions[rule].performMatch(input, start, start + length);
      }
    }

    // Native verification stopped at the 65th member of the final run.
    private void finishLongRun(Latin input, int rule, int start) {
      int at = rule * STRIDE, n = plan[at];
      byte[] text = input.bytes;
      int pos = start + (n - 2) + 65;
      char type = plan[at + 3 + n - 2];
      while (pos < text.length && Anchors.accepts(type, text[pos] & 255)) ++pos;
      if (pos < text.length && text[pos] == plan[at + 3 + n - 1])
        actions[rule].performMatch(input, start, pos + 1);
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
