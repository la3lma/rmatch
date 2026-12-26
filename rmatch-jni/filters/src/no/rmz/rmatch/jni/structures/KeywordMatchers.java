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

/** Independent opt-in path for short literal keyword sets. */
public final class KeywordMatchers {
  private static final int MIN = 16, MAX = 96, CAPACITY = 6144, STRIDE = 17;
  private static final AtomicLong SCANS = new AtomicLong();
  private static final AtomicLong COPIES = new AtomicLong();
  private static final AtomicLong FALLBACKS = new AtomicLong();
  private KeywordMatchers() {}

  public static long nativeScans() { return SCANS.get(); }
  public static long allocationFallbacks() { return FALLBACKS.get(); }
  public static long copyCount() { return COPIES.get(); }

  private static boolean usesFastPath() {
    return "fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"));
  }

  private static boolean allowed(String s) {
    if (s == null || s.length() < 2 || s.length() >= STRIDE) return false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_')) return false;
    }
    return true;
  }

  public static boolean mayApply(List<String> rules) {
    if (rules.size() < MIN || rules.size() > MAX || !usesFastPath()) return false;
    for (String s : rules) if (!allowed(s)) return false;
    return true;
  }

  /** Opt in to JNI for eligible matches on the fastpath engine. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    return usesFastPath() ? new Single(ordinary) : ordinary;
  }

  private static final class Native {
    static { System.loadLibrary("rmatch_keywords"); }
    static native long literalsV1(String text, char[] data, int slots, int from, int[] results);
  }

  private static final class Single implements Matcher {
    private final Matcher ordinary;
    private final String[] words = new String[MAX];
    private final int[] lengths = new int[MAX];
    private final Action[] actions = new Action[MAX];
    private final Set<String> seen = new HashSet<>();
    private int slots;
    private char[] data;
    private boolean rejected, frozen;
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
      if (action == null || slots >= MAX || !allowed(pattern) || !seen.add(pattern)) {
        rejected = true;
        return;
      }
      lengths[slots] = pattern.length();
      words[slots] = pattern;
      actions[slots++] = action;
    }

    private void encode() {
      char[] out = new char[slots * STRIDE];
      for (int i = 0; i < slots; i++) {
        int offset = i * STRIDE;
        out[offset] = (char)words[i].length();
        words[i].getChars(0, words[i].length(), out, offset + 1);
      }
      data = out;
    }

    private void finish(Buffer input, String text, int from) {
      for (int id = 0; id < slots; id++) {
        String word = words[id];
        for (int i = text.indexOf(word, from); i >= 0; i = text.indexOf(word, i + 1))
          actions[id].performMatch(input, i, i + word.length());
      }
    }

    private static final Class<?> STOCK = RMatch.stringBuffer("").getClass();
    private int wideHint;

    // Remember a position, never a String or a decision. Recheck the current
    // input before using it, even when this matcher handled a different buffer.
    private String eligible(Buffer input) {
      if (input == null || input.getClass() != STOCK || !input.hasCharAt(16383)) return null;
      int lo = 16384;
      for (int hi = Integer.MAX_VALUE; lo < hi;) {
        int mid = lo + ((hi - lo) >>> 1);
        if (input.hasCharAt(mid)) lo = mid + 1;
        else hi = mid;
      }
      String text = input.getString(0, lo);
      if (wideHint < lo && text.charAt(wideHint) > 255) return text;
      wideHint = findWide(text, lo);
      return text.charAt(wideHint) > 255 ? text : null;
    }

    private static int findWide(String text, int length) {
      for (int i = 0; i < 16; i++) {
        int at = i * (length / 16);
        if (text.charAt(at) > 255) return at;
      }
      if (text.charAt(length - 1) > 255) return length - 1;
      for (int at = 0; at < 16384; at += 8) if (text.charAt(at) > 255) return at;
      return 0;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      String text = rejected || slots < MIN ? null : eligible(input);
      if (text == null) {
        ordinary.match(input);
        return;
      }
      if (data == null) encode();
      int[] batch = scratch;
      if (batch == null) batch = new int[CAPACITY * 2];
      scratch = null;
      try {
        int limit = text.length() - 1;
        for (int from = 0; from < limit;) {
          long result = Native.literalsV1(text, data, slots, from, batch);
          if (from == 0) SCANS.incrementAndGet();
          if (result == -1 || result == -2) {
            if (result == -1) COPIES.incrementAndGet();
            else FALLBACKS.incrementAndGet();
            if (from == 0) ordinary.match(input);
            else finish(input, text, from);
            return;
          }
          int next = (int)(result >>> 32), count = (int)result;
          if (next <= from || next > limit || count < 0 || count > CAPACITY)
            throw new IllegalStateException("Invalid native batch");
          for (int j = 0; j < 2 * count; j += 64)
            deliver(input, batch, j, Math.min(j + 64, 2 * count));
          from = next;
        }
      } finally {
        scratch = batch;
        if (closed) scratch = null;
      }
    }

    private void deliver(Buffer input, int[] batch, int from, int limit) {
      for (int j = from; j < limit; j += 2) {
        int start = batch[j], id = batch[j + 1];
        actions[id].performMatch(input, start, start + lengths[id]);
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
