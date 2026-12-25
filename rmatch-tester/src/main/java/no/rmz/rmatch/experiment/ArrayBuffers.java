// SPDX-License-Identifier: Apache-2.0
package no.rmz.rmatch.experiment;

import java.util.Objects;
import java.util.function.IntConsumer;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.internal.TripleBuffer;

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

  private static final class Slice implements TripleBuffer {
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

    @Override
    public void forEachTriple(String word, IntConsumer hit) {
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
