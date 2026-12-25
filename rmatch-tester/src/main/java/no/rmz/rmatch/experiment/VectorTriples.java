// SPDX-License-Identifier: Apache-2.0
package no.rmz.rmatch.experiment;

import java.util.function.IntConsumer;
import jdk.incubator.vector.ShortVector;
import jdk.incubator.vector.VectorSpecies;

/** Isolate vector types so the scalar path also runs without the incubator module. */
final class VectorTriples {
  // Pack two groups of starts into a long. Each lane corresponds to one UTF-16 unit.
  private static final VectorSpecies<Short> S =
      ShortVector.SPECIES_PREFERRED.length() <= 32
          ? ShortVector.SPECIES_PREFERRED
          : ShortVector.SPECIES_512;
  private static final int L = S.length();
  private static final int BLOCK = L < 16 ? 2048 : 1024;

  private VectorTriples() {}

  // Split long loops into calls so HotSpot can compile the block early. No copying.
  static int scan(
      final char[] data,
      final int base,
      final int end,
      final short a,
      final short b,
      final short c,
      final IntConsumer hit) {
    int i = base;
    while (i <= end - BLOCK) {
      i = block(data, base, i, i + BLOCK, a, b, c, hit);
    }
    return block(data, base, i, end, a, b, c, hit);
  }

  // end is exclusive in candidate starts. Each load at i + 2 therefore stays inside
  // the slice. Return the first unexamined start for the next block or scalar tail.
  private static int block(
      final char[] data,
      final int base,
      final int from,
      final int end,
      final short a,
      final short b,
      final short c,
      final IntConsumer hit) {
    int i = from;
    for (; i <= end - 2 * L; i += 2 * L) {
      var left =
          ShortVector.fromCharArray(S, data, i)
              .eq(a)
              .and(ShortVector.fromCharArray(S, data, i + 1).eq(b));
      var right =
          ShortVector.fromCharArray(S, data, i + L)
              .eq(a)
              .and(ShortVector.fromCharArray(S, data, i + L + 1).eq(b));
      // With more lanes, skip the two remaining loads when the prefix is absent.
      // Narrow vectors benefited from testing the full triple before branching.
      if (L >= 16 && !left.or(right).anyTrue()) continue;
      left = left.and(ShortVector.fromCharArray(S, data, i + 2).eq(c));
      right = right.and(ShortVector.fromCharArray(S, data, i + L + 2).eq(c));
      if (L < 16 && !left.or(right).anyTrue()) continue;
      long bits = left.toLong() | (right.toLong() << L);
      while (bits != 0) {
        hit.accept(i - base + Long.numberOfTrailingZeros(bits));
        bits &= bits - 1;
      }
    }
    return i;
  }
}
