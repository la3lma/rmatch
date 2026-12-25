// SPDX-License-Identifier: Apache-2.0
package no.rmz.rmatch.experiment;

import java.util.Objects;
import java.util.function.IntConsumer;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;

/** Experimental classpath buffers for long-running single-literal searches. */
public final class ArrayBuffers {
  private ArrayBuffers() {}

  /**
   * Borrow a slice of UTF-16 code units. All offsets are relative to the slice. Keep the contents
   * stable until every scan and reader has finished, including callbacks retaining the view. The
   * same view may be reused between scans.
   */
  public static Buffer wrap(final char[] text, final int offset, final int length) {
    Objects.checkFromIndexSize(offset, length, text.length);
    return new Slice(text, offset, length);
  }

  /**
   * Create a single-threaded experiment using the public rmatch API. Only one plain ASCII
   * three-character literal with one action can specialize a borrowed slice. Other registrations
   * and other buffers use the ordinary matcher.
   */
  public static Matcher newSingleMatcher() {
    return new ArrayMatcher();
  }

  private static final class ArrayMatcher implements Matcher {
    private final Matcher delegate = RMatch.newSingleMatcher();
    private boolean first = true;
    private boolean frozen;
    private boolean closed;
    private String literal;
    private Action action;

    private static boolean isPlainTriple(String pattern) {
      if (pattern.length() != 3) return false;
      for (int i = 0; i < 3; i++) {
        char c = pattern.charAt(i);
        if (c >= 128 || !(Character.isLetterOrDigit(c) || c == ' ' || c == '_')) return false;
      }
      return true;
    }

    @Override
    public void add(String pattern, Action callback) throws RegexpParserException {
      ensureOpen();
      if (frozen) throw new IllegalStateException("Registration is frozen");
      // An identical registration is a no-op. Invalidate the shortcut before attempting
      // any other registration, even if the delegate subsequently rejects it.
      if (action != null && action == callback && literal.equals(pattern)) return;
      boolean initial = first;
      first = false;
      action = null;
      delegate.add(pattern, callback);
      if (initial && isPlainTriple(pattern)) {
        literal = pattern;
        action = callback;
      }
    }

    @Override
    public void match(Buffer input) {
      ensureOpen();
      // A scan can finish, abort or reenter without ever calling the delegate.
      frozen = true;
      if (action != null && input instanceof Slice slice) {
        slice.forEachTriple(literal, hit -> action.performMatch(slice, hit, hit + 3));
      } else {
        delegate.match(input);
      }
    }

    private void ensureOpen() {
      if (closed) throw new IllegalStateException("Matcher is closed");
    }

    @Override
    public void close() {
      closed = true;
      delegate.close();
    }
  }

  private static final class Option {
    static final boolean ENABLED = enabled();

    private static boolean enabled() {
      try {
        return Boolean.getBoolean("rmatch.experimental.vector")
            && ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent();
      } catch (SecurityException denied) {
        return false;
      }
    }
  }

  private static final class Slice implements Buffer {
    private final char[] data;
    private final int base;
    private final int size;

    private Slice(char[] data, int base, int size) {
      this.data = data;
      this.base = base;
      this.size = size;
    }

    @Override
    public boolean hasCharAt(long pos) {
      return pos >= 0 && pos < size;
    }

    @Override
    public char charAt(long pos) {
      return data[base + (int) Objects.checkIndex(pos, (long) size)];
    }

    @Override
    public String getString(long start, long stop) {
      Objects.checkFromToIndex(start, stop, (long) size);
      return new String(data, base + (int) start, (int) (stop - start));
    }

    private void forEachTriple(String word, IntConsumer hit) {
      if (size < 3) return;
      final int end = base + size - 2;
      final char a = word.charAt(0), b = word.charAt(1), c = word.charAt(2);
      int i = base;
      if (size >= 8192 && Option.ENABLED) {
        i = VectorTriples.scan(data, base, end, (short) a, (short) b, (short) c, hit);
      }
      for (; i < end; i++) {
        if (data[i] == a && data[i + 1] == b && data[i + 2] == c) hit.accept(i - base);
      }
    }
  }
}
