package no.rmz.rmatch.jni.wide;

import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Optional JNI searches on eligible string buffers. */
public final class WideMatchers {
  private WideMatchers() {}

  private static final AtomicLong SCANS = new AtomicLong();
  private static final AtomicLong COPIES = new AtomicLong();

  /** Opt in to JNI for eligible matches on the fastpath engine. */
  public static Matcher newSingleMatcher() {
    Matcher ordinary = RMatch.newSingleMatcher();
    if (!"fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))) {
      return ordinary;
    }
    return new Single(ordinary);
  }

  /**
   * Syntactic precheck for one literal, including internal ASCII spaces.
   * Registration still validates the pattern.
   */
  public static boolean supports(String s) {
    if (s == null || s.length() < 4 || s.length() > 32) return false;
    boolean wide = false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      // Keep common spaces out of the kernel's first and last unit filters.
      boolean innerSpace = c == ' ' && i > 0 && i + 1 < s.length();
      if (!innerSpace && c != '·' && !Character.isLetterOrDigit(c)) return false;
      wide |= c > 255;
    }
    return wide;
  }

  /** Number of scans that entered the native path, including aborts. */
  public static long nativeScans() { return SCANS.get(); }

  /** Number of times the VM returned a copy instead of lending storage. */
  public static long copyCount() { return COPIES.get(); }

  private static final class Single implements Matcher {
    private static final Class<?> STRING = RMatch.stringBuffer("").getClass();
    private static final int MINIMUM = 16_384;
    private final Matcher ordinary;
    private boolean frozen;
    private volatile boolean closed;
    private boolean registered;
    private Action action;
    private String literal;
    private volatile int[] scratch;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String pattern, Action a) throws RegexpParserException {
      if (frozen || closed) throw new IllegalStateException("Matcher is frozen or closed");
      ordinary.add(pattern, a);
      action = null;
      if (!registered && supports(pattern)) {
        action = a;
        literal = pattern;
      }
      registered = true;
    }

    // Buffer has no public length method. Never probe custom or streaming implementations.
    private static String eligible(Buffer input) {
      if (input == null || input.getClass() != STRING || !input.hasCharAt(MINIMUM - 1)) return null;
      int lo = MINIMUM;
      int hi = Integer.MAX_VALUE;
      while (lo < hi) {
        int mid = lo + ((hi - lo) >>> 1);
        if (input.hasCharAt(mid)) lo = mid + 1;
        else hi = mid;
      }
      // Positive evidence only. Avoid widening a compact String on every loan.
      int step = lo / 16;
      for (int i = 0; i < 16; i++) {
        if (input.charAt(i * step) > 255) return input.getString(0, lo);
      }
      return input.charAt(lo - 1) > 255 ? input.getString(0, lo) : null;
    }

    @Override public synchronized void match(Buffer input) {
      if (closed) throw new IllegalStateException("Matcher is closed");
      frozen = true;
      String s = action == null ? null : eligible(input);
      if (s == null) {
        ordinary.match(input);
        return;
      }
      int[] batch = scratch;  // read once because close() can clear the cache
      if (batch == null) batch = new int[Kernel.CAPACITY];
      scratch = null; // nested callbacks must not overwrite this batch
      try {
        int cursor = 0;
        int limit = s.length() - literal.length() + 1;
        while (cursor < limit) {
          long progress = Kernel.next(s, literal, cursor, batch);
          if (cursor == 0) SCANS.incrementAndGet();
          if (progress == -1) {
            // A VM is allowed to copy. Never reacquire or replay an emitted prefix.
            COPIES.incrementAndGet();
            if (cursor == 0) ordinary.match(input);
            else finish(input, s, cursor);
            return;
          }
          int next = (int) (progress >>> 32);
          int count = (int) progress;
          if (next <= cursor || next > limit || count < 0 || count > batch.length) {
            throw new IllegalStateException("Invalid scan progress");
          }
          emit(input, batch, count);
          cursor = next;
        }
      } finally {
        if (!closed) scratch = batch;
      }
    }

    private void emit(Buffer in, int[] batch, int n) {
      for (int i = 0; i < n; i++) action.performMatch(in, batch[i], batch[i] + literal.length());
    }

    private void finish(Buffer input, String s, int cursor) {
      for (int i = s.indexOf(literal, cursor); i >= 0; i = s.indexOf(literal, i + 1)) {
        action.performMatch(input, i, i + literal.length());
      }
    }

    // A callback may ask another thread to close this matcher.
    @Override public void close() {
      if (!closed) {
        closed = true;
        scratch = null;
        ordinary.close();
      }
    }
  }
}
