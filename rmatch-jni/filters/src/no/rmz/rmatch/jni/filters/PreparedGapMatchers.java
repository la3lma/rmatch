package no.rmz.rmatch.jni.filters;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Explicit, reusable input for a literal prefix, whitespace run and literal suffix. */
public final class PreparedGapMatchers {
  private PreparedGapMatchers() {}

  private static final AtomicLong SCANS = new AtomicLong();

  /** Number of searches that entered the prepared scanner. */
  public static long nativeScans() { return SCANS.get(); }

  /**
   * Retains the original String and adds one byte per UTF-16 unit. The immutable
   * view is independent of the rule and can be shared by multiple matchers.
   */
  public static Buffer prepare(String text) {
    return new View(Objects.requireNonNull(text));
  }

  private static final class View implements Buffer {
    private static final boolean SAFE_REPLACEMENT = safeReplacement();
    final String text;
    final byte[] units;

    View(String text) {
      this.text = text;
      units = encode(text);
    }

    private static boolean safeReplacement() {
      byte[] bytes = StandardCharsets.ISO_8859_1.newEncoder().replacement();
      return bytes.length == 1 && bytes[0] == '?';
    }

    private static byte[] encode(String text) {
      // Latin-1 bytes above 127 and '?' cannot occur in either literal
      // or in whitespace. A surrogate pair can shrink to one replacement.
      if (SAFE_REPLACEMENT) {
        byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
        if (bytes.length == text.length()) return bytes;
      }
      byte[] bytes = new byte[text.length()];
      for (int i = 0; i < bytes.length; ++i) {
        char c = text.charAt(i);
        bytes[i] = c < 128 ? (byte)c : -1;
      }
      return bytes;
    }

    @Override public boolean hasCharAt(long i) { return i >= 0 && i < units.length; }
    @Override public char charAt(long i) { return text.charAt(Math.toIntExact(i)); }
    @Override public String getString(long start, long stop) {
      return text.substring(Math.toIntExact(start), Math.toIntExact(stop));
    }
  }

  /** Opt in for one matcher. Ineligible searches use the ordinary Java implementation. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))
        ? new Single(ordinary) : ordinary;
  }

  private static final class Native {
    static { System.loadLibrary("rmatch_prepared_gaps"); }
    static native long nextV1(byte[] text, byte[] prefix, byte[] suffix, int from, int[] results);
  }

  private static final class Single implements Matcher {
    private final Matcher ordinary;
    private boolean frozen, rejected;
    private volatile boolean closed;
    private volatile int[] scratch;
    private byte[] prefix, suffix;
    private String left, right;
    private Action action;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String rule, Action callback) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      boolean accepted = false;
      try {
        ordinary.add(rule, callback);
        accepted = true;
      } finally {
        if (!accepted) rejected = true;
      }
      if (rejected || action != null || callback == null || !FilterMatchers.supportsGap(rule)) {
        rejected = true;
        return;
      }
      int split = rule.indexOf("\\s+");
      left = rule.substring(0, split);
      prefix = left.getBytes(StandardCharsets.US_ASCII);
      right = rule.substring(split + 3);
      suffix = right.getBytes(StandardCharsets.US_ASCII);
      action = callback;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      if (rejected || action == null || !(input instanceof View view) || view.units.length < Kernel.WINDOW) {
        ordinary.match(input);
        return;
      }
      int[] batch = scratch;
      scratch = null;
      if (batch == null) batch = new int[2 * Kernel.CAPACITY];
      try {
        int limit = view.units.length - prefix.length - suffix.length;
        for (int from = 0; from < limit;) {
          long result = Native.nextV1(view.units, prefix, suffix, from, batch);
          if (from == 0) SCANS.incrementAndGet();
          if (result == -1) {
            // Avoid another whole-array copy on every remaining window.
            for (int i = view.text.indexOf(left, from); i >= 0 && i < limit;
                 i = view.text.indexOf(left, i + 1)) {
              finish(view, i);
            }
            return;
          }
          int next = (int)(result >>> 32), count = (int)result;
          if (next <= from || next > limit || count < 0 || count > Kernel.CAPACITY)
            throw new IllegalStateException("Invalid native batch");
          for (int j = 0; j < 2 * count; j += 2) {
            int start = batch[j], end = batch[j + 1];
            if (end == 0) finish(view, start);
            else action.performMatch(input, start, end);
          }
          from = next;
        }
      } finally {
        scratch = batch;
        if (closed) scratch = null;
      }
    }

    // Complete a long gap or a copied-array candidate after release.
    private void finish(View view, int start) {
      int first = start + prefix.length, i = first;
      while (i < view.units.length) {
        int c = view.units[i];
        if (c != ' ' && !(c >= 9 && c <= 13)) break;
        ++i;
      }
      if (i > first && view.text.startsWith(right, i)) action.performMatch(view, start, i + suffix.length);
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
