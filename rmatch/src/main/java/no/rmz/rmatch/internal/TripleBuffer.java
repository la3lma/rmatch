// SPDX-License-Identifier: Apache-2.0
package no.rmz.rmatch.internal;

import java.util.function.IntConsumer;
import no.rmz.rmatch.Buffer;

/** Optional classpath experiment. No Vector API dependency in the library. */
public interface TripleBuffer extends Buffer {
  /** Report all start offsets of a three-character ASCII literal, including overlaps. */
  void forEachTriple(String literal, IntConsumer hit);
}
