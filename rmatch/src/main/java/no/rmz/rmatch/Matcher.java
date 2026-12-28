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

import java.util.Set;

/**
 * Register regular expressions and report matching spans through {@link Action} callbacks.
 * Construct a matcher with {@link RMatch#newSingleMatcher()}, {@link RMatch#newMatcher(int)} or
 * {@link RMatch#newMatcher()}.
 *
 * <h2>Match selection</h2>
 *
 * <p>Each expression independently reports its longest nonempty match at each starting position.
 * Starts may overlap. For example, {@code a+} on {@code aaa} reports {@code [0,3)}, {@code [1,3)}
 * and {@code [2,3)}. An additional rule {@code a} would also report its own three matches. Callback
 * order is unspecified. Use {@code buffer.getString(start, end)} for the matched text.
 *
 * <h2>Expression syntax</h2>
 *
 * <p>Patterns support alternatives, grouping, repetition, character classes and assertions. A dot
 * includes line feeds. The anchors {@code ^} and {@code $} match line boundaries. Word boundaries,
 * shorthand classes such as {@code \w} and POSIX classes such as {@code [[:digit:]]} use ASCII
 * definitions. A two-digit hexadecimal escape such as {@code \x41} denotes one character. Double
 * the backslash in a Java string literal, as in {@code "\\x41"}.
 *
 * <p>Groups do not capture. Lookaround, backreferences, lazy quantifiers and scoped flags are
 * unsupported. Use {@link AsciiRuleSet} for the separate record-presence grammar.
 *
 * <h2>Lifecycle and concurrency</h2>
 *
 * <p>Register all patterns before the first scan, then reuse the matcher for successive inputs.
 * Construct a replacement when the pattern set changes. Use try-with-resources to close each
 * matcher. A closed matcher accepts only further calls to {@link #close()}.
 *
 * <p>Use one caller at a time. In particular, do not start another scan on the same matcher from a
 * callback. Partitioned matchers run scans internally on multiple workers. Actions shared by
 * several expressions must be prepared for concurrent invocations.
 *
 * @see <a href="https://github.com/la3lma/rmatch/blob/main/docs/regex-syntax-and-semantics.md">Full
 *     syntax and matching semantics on the main branch</a>
 */
public interface Matcher extends AutoCloseable {

  /**
   * Register a regular expression and the action to invoke whenever that expression matches.
   *
   * <p>Registration uses action object identity. Registering the same action instance again for the
   * same expression has no additional effect. Distinct instances remain distinct even if {@link
   * Object#equals(Object)} considers them equal. Each registered action receives one callback per
   * reported match of its expression.
   *
   * @param r regular-expression text in the rmatch supported syntax subset
   * @param a action to run for each match
   * @throws RegexpParserException if {@code r} cannot be parsed by the supported rmatch syntax
   * @throws IllegalStateException if matching has started or the matcher has been closed
   */
  void add(final String r, final Action a) throws RegexpParserException;

  /**
   * Register a regular expression with per-pattern option flags.
   *
   * <p>Flags are applied as inline prefixes before registration. For example, adding {@code "cat"}
   * with {@link PatternFlag#CASE_INSENSITIVE} and adding {@code "(?i)cat"} with the same action
   * instance register that action just once.
   *
   * @param r regular-expression text in the rmatch supported syntax subset
   * @param flags per-pattern options, with an empty or {@code null} set meaning no flags
   * @param a action to run for each match
   * @throws RegexpParserException if {@code r} cannot be parsed by the supported rmatch syntax
   * @throws IllegalStateException if matching has started or the matcher has been closed
   */
  default void add(final String r, final Set<PatternFlag> flags, final Action a)
      throws RegexpParserException {
    add(PatternFlag.applyTo(r, flags), a);
  }

  /**
   * Scan the supplied buffer with all currently registered expressions.
   *
   * <p>Callbacks receive the same buffer instance and half-open {@code [start, end)} offsets.
   * Collect and sort results if order matters, even when using a single engine. The first call
   * permanently freezes registration, even if the buffer is empty or the scan fails.
   *
   * <p>An action failure aborts the affected scan. Other partitions run to completion, then the
   * first recorded failure propagates to the caller. A {@link RuntimeException} or {@link Error} is
   * rethrown unchanged. Callbacks already delivered are not rolled back. The matcher remains usable
   * after an action failure.
   *
   * <p>If the calling thread is interrupted while waiting for workers, its interrupt status is
   * restored and this method throws. Workers may still be reading the buffer and invoking actions
   * in that case.
   *
   * @param b input to scan, usually created by {@link RMatch#stringBuffer(String)}
   * @throws IllegalStateException if the matcher is closed or the caller is interrupted while
   *     waiting for workers
   */
  void match(final Buffer b);

  /**
   * Release resources owned by the matcher.
   *
   * <p>Partitioned matchers own non-daemon worker threads that can keep the JVM alive. Prefer
   * try-with-resources. Closing is idempotent. If interrupted while waiting for worker threads to
   * terminate, the caller regains control with its interrupt flag set.
   */
  @Override
  void close();
}
