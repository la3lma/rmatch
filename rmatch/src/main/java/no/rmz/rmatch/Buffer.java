/**
 * Copyright 2012. Bjørn Remseth (rmz@rmz.no).
 *
 * <p>Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 * <p>http://www.apache.org/licenses/LICENSE-2.0
 *
 * <p>Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package no.rmz.rmatch;

/**
 * Input text with stable, zero-based positions. One position represents one Java {@code char} (a
 * UTF-16 code unit). Each matcher keeps its own cursor. {@link RMatch#stringBuffer(String)}
 * provides a shareable immutable implementation.
 *
 * <p>A partitioned matcher can read one buffer from several workers at different positions.
 * Implementations must support concurrent readers. Each engine scans forward and may look back one
 * character to check context. A bounded buffer must retain enough input for the slowest reader.
 * Callbacks that use {@link #getString(long, long)} may need earlier characters as well.
 *
 * <p>Positions are {@code long} so custom buffers can address inputs beyond the {@code int} range.
 * A single returned {@link String} is still subject to Java string length limits.
 */
public interface Buffer {

  /**
   * Return whether the input contains a character at the given position.
   *
   * <p>For nonnegative positions, {@code false} means the end of the input has been reached. A
   * stream-backed implementation may block while fetching data. It must distinguish a temporary
   * lack of data from the end of input.
   *
   * @param pos zero-based position
   * @return {@code true} if {@link #charAt(long)} is defined for {@code pos}
   */
  boolean hasCharAt(long pos);

  /**
   * Return the character at the given position.
   *
   * <p>Defined when {@link #hasCharAt(long)} is {@code true} for {@code pos}.
   *
   * @param pos zero-based position
   * @return character at {@code pos}
   */
  char charAt(long pos);

  /**
   * Return the text in the half-open range {@code [start, stop)}.
   *
   * <p>The {@code stop} argument is exclusive, matching {@link String#substring(int, int)}. Match
   * callbacks use the same convention, so callback text is recovered with {@code
   * buffer.getString(start, end)}.
   *
   * <p>The default implementation reads the range with {@link #charAt(long)}. A bounded buffer may
   * restrict this operation to its documented retention window.
   *
   * @param start zero-based inclusive start offset
   * @param stop zero-based exclusive stop offset
   * @return text in the half-open range {@code [start, stop)}
   */
  default String getString(final long start, final long stop) {
    final StringBuilder sb = new StringBuilder(Math.toIntExact(stop - start));
    for (long i = start; i < stop; i++) {
      sb.append(charAt(i));
    }
    return sb.toString();
  }
}
