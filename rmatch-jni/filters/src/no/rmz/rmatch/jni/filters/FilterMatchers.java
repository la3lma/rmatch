package no.rmz.rmatch.jni.filters;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Experimental filters for long string buffers. */
public final class FilterMatchers {
  private static final AtomicLong SCANS = new AtomicLong();
  private static final AtomicLong COPIES = new AtomicLong();

  private FilterMatchers() {}

  /** Opt in to JNI for eligible matches on the fastpath engine. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    if (!"fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))) {
      return ordinary;
    }
    return new Single(ordinary);
  }

  /** Scans entering the native filter, including scans interrupted by callbacks. */
  public static long nativeScans() { return SCANS.get(); }

  /** Scans where the VM copied a string and the matcher resumed in Java. */
  public static long copyCount() { return COPIES.get(); }

  /** Syntactic check for one supported prefix, whitespace run and suffix. */
  public static boolean supportsGap(String pattern) {
    if (pattern == null) return false;
    int at = pattern.indexOf("\\s+");
    int rest = pattern.length() - at - 3;
    return at >= 3 && at <= 32 && rest >= 1 && rest <= 32
        && alnum(pattern, 0, at) && alnum(pattern, at + 3, pattern.length());
  }

  private static boolean alnum(String s, int from, int end) {
    for (int i = from; i < end; i++) {
      char c = s.charAt(i);
      if (!(c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z')) return false;
    }
    return true;
  }

  /** True only for the complete, duplicate-free set of ASCII spellings. */
  public static boolean supportsCaseFamily(List<String> rules) {
    if (rules == null || rules.size() < 8 || rules.size() > 64) return false;
    String word = Family.fold(rules.get(0));
    if (word == null || rules.size() != (1 << word.length())) return false;
    long seen = 0;
    for (String rule : rules) {
      int slot = Family.slot(rule, word);
      if (slot < 0 || (seen & (1L << slot)) != 0) return false;
      seen |= 1L << slot;
    }
    return true;
  }

  private static final class Family {
    final String word;
    final Action[] actions;
    int size;

    Family(String word) {
      this.word = word;
      this.actions = new Action[1 << word.length()];
    }

    static String fold(String pattern) {
      if (pattern == null || pattern.length() < 3 || pattern.length() > 6) return null;
      char[] chars = pattern.toCharArray();
      for (int i = 0; i < chars.length; i++) {
        chars[i] |= 32;
        if (chars[i] < 'a' || chars[i] > 'z') return null;
      }
      return new String(chars);
    }

    static int slot(String spelling, String word) {
      if (spelling == null || spelling.length() != word.length()) return -1;
      return slot(spelling, 0, word);
    }

    // Full UTF-16 comparisons. Only ASCII upper/lower spellings can match.
    static int slot(String text, int start, String word) {
      int bits = 0;
      for (int i = 0; i < word.length(); i++) {
        int c = text.charAt(start + i);
        if ((c | 32) != word.charAt(i)) return -1;
        if ((c & 32) == 0) bits |= 1 << i;
      }
      return bits;
    }

    boolean register(String pattern, Action a) {
      int id = slot(pattern, word);
      if (id < 0 || actions[id] != null || a == null) return false;
      actions[id] = a;
      size++;
      return true;
    }
  }

  private static final class Single implements Matcher {
    private static final Class<?> STOCK = RMatch.stringBuffer("").getClass();
    private static final int MINIMUM = Kernel.WINDOW;
    private final Matcher ordinary;
    private boolean frozen;
    private volatile boolean closed;
    private boolean rejected;
    private String prefix;
    private String suffix;
    private Action action;
    private Family family;
    private volatile int[] scratch;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String pattern, Action a) throws RegexpParserException {
      if (closed || frozen) throw new IllegalStateException("Matcher is closed or frozen");
      boolean accepted = false;
      try {
        ordinary.add(pattern, a);
        accepted = true;
      } finally {
        // A failed registration may have already changed the ordinary matcher.
        if (!accepted) rejected = true;
      }
      if (rejected) return;
      if (prefix == null && supportsGap(pattern)) {
        int split = pattern.indexOf("\\s+");
        prefix = pattern.substring(0, split);
        suffix = pattern.substring(split + 3);
        action = a;
        return;
      }
      if (prefix == null) {
        String word = Family.fold(pattern);
        if (word != null) {
          family = new Family(word);
          prefix = word;
          suffix = ""; // A case plan has no suffix.
        }
      }
      if (family == null || !family.register(pattern, a)) rejected = true;
    }

    // Never inspect a custom or streaming buffer. Only a unit above 255 proves
    // that a compact Latin-1 representation cannot be in use.
    private static String eligible(Buffer input) {
      if (input == null || input.getClass() != STOCK || !input.hasCharAt(MINIMUM - 1)) return null;
      int lo = MINIMUM, hi = Integer.MAX_VALUE;
      while (lo < hi) {
        int mid = lo + ((hi - lo) >>> 1);
        if (input.hasCharAt(mid)) lo = mid + 1;
        else hi = mid;
      }
      int step = lo / 16;
      for (int i = 0; i < 16; i++) {
        if (input.charAt(i * step) > 255) return input.getString(0, lo);
      }
      return input.charAt(lo - 1) > 255 ? input.getString(0, lo) : null;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      boolean ready = family == null ? action != null : family.size == family.actions.length;
      String text = rejected || !ready ? null : eligible(input);
      if (text == null) {
        ordinary.match(input);
        return;
      }
      int limit = text.length() - prefix.length() + (family == null ? -suffix.length() : 1);
      int[] batch = scratch;
      if (batch == null) batch = new int[2 * Kernel.CAPACITY];
      scratch = null; // A nested match must not overwrite the active batch.
      try {
        int from = 0;
        while (from < limit) {
          long progress = Kernel.next(text, prefix, suffix, from, batch);
          if (from == 0) SCANS.incrementAndGet();
          if (progress == -1) {
            COPIES.incrementAndGet();
            if (from == 0) ordinary.match(input);
            else finish(input, text, from, limit);
            return;
          }
          int next = (int)(progress >>> 32), count = (int)progress;
          if (next <= from || next > limit || count < 0 || count > Kernel.CAPACITY) {
            throw new IllegalStateException("Invalid native batch");
          }
          if (family == null) emit(input, text, batch, count);
          else emitCase(input, batch, count);
          from = next;
        }
      } finally {
        if (!closed) scratch = batch;
      }
    }

    private void emitCase(Buffer in, int[] batch, int count) {
      Action[] actions = family.actions;
      int width = prefix.length();
      for (int j = 0, end = count * 2; j < end; j += 2) {
        int start = batch[j];
        actions[batch[j + 1]].performMatch(in, start, start + width);
      }
    }

    private void emit(Buffer in, String text, int[] batch, int count) {
      for (int j = 0; j < count * 2; j += 2) {
        int start = batch[j], end = batch[j + 1];
        if (end == 0) gap(in, text, start);
        else action.performMatch(in, start, end);
      }
    }

    // Used after a long gap, or for the unpublished remainder if the VM copied.
    private void gap(Buffer in, String text, int start) {
      int first = start + prefix.length(), i = first;
      while (i < text.length()) {
        char c = text.charAt(i);
        if (c != ' ' && !(c >= '\t' && c <= '\r')) break;
        i++;
      }
      if (i > first && text.startsWith(suffix, i)) action.performMatch(in, start, i + suffix.length());
    }

    private void finish(Buffer in, String text, int from, int limit) {
      if (family != null) {
        for (int i = from; i < limit; i++) {
          int id = Family.slot(text, i, prefix);
          if (id >= 0) family.actions[id].performMatch(in, i, i + prefix.length());
        }
        return;
      }
      for (int i = text.indexOf(prefix, from); i >= 0 && i < limit; i = text.indexOf(prefix, i + 1)) {
        gap(in, text, i);
      }
    }

    // Callbacks may request close from another thread.
    @Override public void close() {
      if (!closed) {
        closed = true;
        scratch = null;
        ordinary.close();
      }
    }
  }
}
