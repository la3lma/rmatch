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

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import no.rmz.rmatch.impls.MatcherFactory;
import no.rmz.rmatch.utils.RegexStringBuffer;

/**
 * Create pure Java {@link Matcher} instances and string-backed {@link Buffer} inputs.
 *
 * <p>Use {@link #newSingleMatcher()} to run callbacks on the calling thread. Use {@link
 * #newMatcher(int)} to divide a large pattern set among workers or {@link #newMatcher()} to let the
 * library choose the partition count. All three factories use the same match selection rules. For
 * rule IDs per ASCII record, see {@link AsciiRuleSet}.
 *
 * <p>All {@code stringBuffer} overloads materialize the entire input as a {@link String}. For a
 * custom input source, implement {@link Buffer} with stable positional access.
 *
 * @see <a href="https://la3lma.github.io/rmatch-performance-measurements/">Workloads, timings and
 *     benchmark methodology</a>
 */
public final class RMatch {

  /**
   * Create the recommended matcher for this runtime.
   *
   * <p>The automatic choice depends on available processors. It may create a partitioned matcher
   * that invokes actions concurrently. Measure your workload with {@link #newMatcher(int)} to
   * compare different partition counts.
   *
   * @return new matcher instance ready for pattern registration
   */
  public static Matcher newMatcher() {
    return MatcherFactory.newMatcher();
  }

  /**
   * Create a matcher with application-selected parallelism.
   *
   * <p>The value controls how many pattern partitions are created and, for values greater than one,
   * the maximum number of worker threads that scan those partitions concurrently. Every partition
   * scans the same input buffer with its share of the registered patterns. More parallelism can
   * therefore improve a sufficiently large many-pattern workload, but it also consumes more memory
   * and memory bandwidth and may make smaller workloads slower.
   *
   * <p>A value of one is equivalent to {@link #newSingleMatcher()} and does not create a worker
   * pool. Values through 1024 are supported so that large servers and workstations can use their
   * available hardware without an artificially low ceiling. Callers selecting very high values are
   * responsible for ensuring that the JVM and operating system can support the corresponding number
   * of platform threads.
   *
   * @param parallelism requested pattern partitions and maximum concurrent workers
   * @return new matcher instance ready for pattern registration
   * @throws IllegalArgumentException if {@code parallelism} is outside the range 1 through 1024
   */
  public static Matcher newMatcher(final int parallelism) {
    return MatcherFactory.newMatcher(parallelism);
  }

  /**
   * Create a single-engine matcher.
   *
   * <p>Callbacks run on the thread that calls {@link Matcher#match(Buffer)}. Their order remains
   * unspecified.
   *
   * @return new single-engine matcher instance
   */
  public static Matcher newSingleMatcher() {
    return MatcherFactory.newSingleMatcher();
  }

  /**
   * Adapt a {@link String} to the {@link Buffer} interface consumed by matchers.
   *
   * <p>The returned buffer can be shared by concurrent readers. Its offsets count UTF-16 code
   * units, just like {@link String#substring(int, int)}.
   *
   * @param text input text to scan
   * @return independent buffer over {@code text}
   */
  public static Buffer stringBuffer(final String text) {
    return new RegexStringBuffer(text);
  }

  /**
   * Adapt a character sequence by materializing it as a {@link String}.
   *
   * @param text input text to scan
   * @return independent buffer over {@code text.toString()}
   */
  public static Buffer stringBuffer(final CharSequence text) {
    return stringBuffer(text.toString());
  }

  /**
   * Read a finite text file completely and adapt it as a string-backed buffer.
   *
   * @param path path to read
   * @param charset charset used to decode file bytes
   * @return independent buffer over the decoded file contents
   * @throws IOException if the file cannot be read
   */
  public static Buffer stringBuffer(final Path path, final Charset charset) throws IOException {
    return stringBuffer(Files.readString(path, charset));
  }

  /**
   * Read a finite character stream completely and adapt it as a string-backed buffer.
   *
   * <p>The reader is consumed but not closed.
   *
   * @param reader reader to consume
   * @return independent buffer over the consumed characters
   * @throws IOException if the reader cannot be read
   */
  public static Buffer stringBuffer(final Reader reader) throws IOException {
    final StringBuilder sb = new StringBuilder();
    final char[] chunk = new char[8192];
    int read;
    while ((read = reader.read(chunk)) != -1) {
      sb.append(chunk, 0, read);
    }
    return stringBuffer(sb.toString());
  }

  /**
   * Read a finite byte stream completely, decode it, and adapt it as a string-backed buffer.
   *
   * <p>The stream is consumed but not closed.
   *
   * @param stream stream to consume
   * @param charset charset used to decode stream bytes
   * @return independent buffer over the decoded stream contents
   * @throws IOException if the stream cannot be read
   */
  public static Buffer stringBuffer(final InputStream stream, final Charset charset)
      throws IOException {
    return stringBuffer(new String(stream.readAllBytes(), charset));
  }

  private RMatch() {}
}
