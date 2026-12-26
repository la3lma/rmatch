package no.rmz.rmatch.jni.structures;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Standalone optional scanner. No dependencies on other native modules. */
public final class StructureMatchers {
  private static final AtomicLong SCANS = new AtomicLong();
  private static final AtomicLong COPIES = new AtomicLong();

  private StructureMatchers() {}

  public static long nativeScans() { return SCANS.get(); }
  public static long copyCount() { return COPIES.get(); }

  private static boolean usesFastPath() {
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"));
  }

  /** Opt in to JNI for eligible matches on the fastpath engine. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    return usesFastPath() ? new Single(ordinary) : ordinary;
  }

  /** Cheap application-level screen. Registration always validates the entire set. */
  public static boolean mayApply(List<String> expressions) {
    if (expressions.size() > Plan.LIMIT || !usesFastPath()) return false;
    for (String expr : expressions) {
      if (expr != null && expr.contains("][") && expr.contains("]*")) return true;
    }
    return false;
  }

  private static final Class<?> STOCK = RMatch.stringBuffer("").getClass();

  static String eligible(Buffer input) {
    if (input == null || input.getClass() != STOCK || !input.hasCharAt(16383)) return null;
    int lo = 16384;
    for (int hi = Integer.MAX_VALUE; lo < hi;) {
      int mid = lo + ((hi - lo) >>> 1);
      if (input.hasCharAt(mid)) lo = mid + 1;
      else hi = mid;
    }
    String s = input.getString(0, lo);
    // Positive evidence only. Missing a non-Latin-1 island causes a safe fallback.
    for (int i = 0; i < 16; i++) if (s.charAt(i * (lo / 16)) > 255) return s;
    if (s.charAt(lo - 1) > 255) return s;
    for (int i = 0; i < 16384; i += 8) if (s.charAt(i) > 255) return s;
    return null;
  }

  private static final class Native {
    static { System.loadLibrary("rmatch_structures"); }
    static native long batchV1(String text, char[] data, int slots, int from, int[] results);
  }

  private static final class Single implements Matcher {
    private static final int CAPACITY = 1024;
    private final Matcher ordinary;
    private final Plan[] rules = new Plan[Plan.LIMIT];
    private final Action[] actions = new Action[Plan.LIMIT];
    private final char[] data = new char[Plan.LIMIT * Plan.STRIDE];
    private final Set<String> seen = new HashSet<>();
    private int slots;
    private boolean identifiers, rejected, frozen;
    private volatile boolean closed;
    private volatile int[] scratch;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String pattern, Action action) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      boolean accepted = false;
      try {
        ordinary.add(pattern, action);
        accepted = true;
      } finally {
        if (!accepted) rejected = true;
      }
      if (rejected) return;
      List<Plan> parsed = Plan.parse(pattern);
      if (action == null || parsed == null || !seen.add(pattern) || slots + parsed.size() > Plan.LIMIT) {
        rejected = true;
        return;
      }
      for (Plan p : parsed) {
        identifiers |= p.first() != 0;
        p.encode(data, slots);
        rules[slots] = p;
        actions[slots++] = action;
      }
    }

    private void finish(Buffer input, String text, int from) {
      for (int i = from; i < text.length() - 2; i++) {
        for (int id = 0; id < slots; id++) {
          int end = rules[id].verify(text, i);
          if (end != 0) actions[id].performMatch(input, i, end);
        }
      }
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      String text = rejected || !identifiers ? null : eligible(input);
      if (text == null) {
        ordinary.match(input);
        return;
      }
      int[] batch = scratch;
      if (batch == null) batch = new int[CAPACITY * 3];
      scratch = null;
      try {
        int limit = text.length() - 2;
        for (int from = 0; from < limit;) {
          long result = Native.batchV1(text, data, slots, from, batch);
          if (from == 0) SCANS.incrementAndGet();
          if (result == -1) {
            COPIES.incrementAndGet();
            if (from == 0) ordinary.match(input);
            else finish(input, text, from);
            return;
          }
          int next = (int)(result >>> 32), count = (int)result;
          if (next <= from || next > limit || count < 0 || count > CAPACITY) {
            throw new IllegalStateException("Invalid native batch");
          }
          for (int j = 0; j < 3 * count; j += 3) {
            int start = batch[j], end = batch[j + 1], id = batch[j + 2];
            if (end == 0) end = rules[id].verify(text, start);
            if (end != 0) actions[id].performMatch(input, start, end);
          }
          from = next;
        }
      } finally {
        scratch = batch;
        if (closed) scratch = null;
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
