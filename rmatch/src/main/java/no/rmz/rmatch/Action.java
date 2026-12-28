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
 * Callback invoked when a registered expression matches an input buffer.
 *
 * <p>Register an action with {@link Matcher#add(String, Action)}. The callback receives the buffer
 * and the span of the entire match. To distinguish rules, register a separate action for each rule
 * that captures its ID. Callback order is unspecified.
 *
 * <p>A partitioned matcher may invoke the same action concurrently when it is shared by several
 * expressions. Protect shared mutable state, for example with a concurrent collection or a {@link
 * java.util.concurrent.atomic.LongAdder}. {@link RMatch#newSingleMatcher()} invokes actions on the
 * calling thread.
 *
 * <p>Throwing from an action aborts the affected partition. See {@link Matcher#match(Buffer)} for
 * how failures reach the caller.
 */
public interface Action {

  /**
   * Handle a single match.
   *
   * <p>The span is half-open. Recover its text with {@code b.getString(start, end)} and its length
   * with {@code end - start}. For a buffer with limited retention, the application must keep the
   * required range available until the text is read.
   *
   * @param b buffer where the match occurred
   * @param start zero-based inclusive start offset of the match
   * @param end zero-based exclusive end offset of the match
   */
  void performMatch(final Buffer b, final long start, final long end);
}
