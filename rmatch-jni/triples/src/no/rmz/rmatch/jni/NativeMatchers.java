package no.rmz.rmatch.jni;

import java.util.concurrent.atomic.AtomicLong;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Optional JNI searches on eligible string buffers. */
public final class NativeMatchers {
  private NativeMatchers() {}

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
    private int literal;
    private volatile int[] scratch;

    Single(Matcher ordinary) { this.ordinary = ordinary; }

    @Override public synchronized void add(String pattern, Action a) throws RegexpParserException {
      if (frozen || closed) throw new IllegalStateException("Matcher is frozen or closed");
      ordinary.add(pattern, a);
      action = null;
      if (!registered && pattern.length() == 3
          && ascii(pattern.charAt(0)) && ascii(pattern.charAt(1)) && ascii(pattern.charAt(2))) {
        action = a;
        literal = pattern.charAt(0) | (pattern.charAt(1) << 8) | (pattern.charAt(2) << 16);
      }
      registered = true;
    }

    private static boolean ascii(char c) {
      return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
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
      // close() may clear the reusable array concurrently. Keep one local snapshot.
      int[] batch = scratch;
      if (batch == null) batch = new int[Kernel.CAPACITY];
      scratch = null; // nested callbacks must not overwrite this batch
      try {
        int cursor = 0;
        int limit = s.length() - 2;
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
        scratch = batch;
        if (closed) scratch = null;
      }
    }

    private void emit(Buffer in, int[] batch, int n) {
      for (int i = 0; i < n; i++) action.performMatch(in, batch[i], batch[i] + 3);
    }

    private void finish(Buffer input, String s, int cursor) {
      for (int i = cursor; i < s.length() - 2; i++) {
        if (s.charAt(i) == (literal & 255) && s.charAt(i+1) == ((literal >>> 8) & 255)
            && s.charAt(i+2) == (literal >>> 16)) action.performMatch(input, i, i + 3);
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
