/*
 * Copyright 2026. Bjørn Remseth (rmz@rmz.no).
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package no.rmz.rmatch.lines;

import java.util.Objects;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.RMatch;

/**
 * A reusable search for whole lines containing a repeated token. This explicit line dialect treats
 * LF as the only separator. Dot never crosses LF. The ordinary rmatch matcher has different dot
 * semantics.
 */
public final class LineMatcher {
  private static final String PREFIX = "(?m)^.*";
  private static final String GAP = ".*";
  private static final int MAX_COUNTED_REPETITION = 1000;

  private final String word;
  private final char alternative;
  private final int count;
  private final Action action;

  private LineMatcher(String word, char alternative, int count, Action action) {
    this.word = word;
    this.alternative = alternative;
    this.count = count;
    this.action = action;
  }

  /**
   * Compile a whole-line search, for example {@code (?m)^.*1.*1.*$} or {@code (?m)^.*(100.*){5}$}.
   * Each token is the same literal word of BMP letters or digits, or a class with two distinct BMP
   * letters or digits. The token and trailing dot-star may be repeated explicitly or with a single
   * exact count from 1 through 1000.
   *
   * @param expression explicit multiline expression with both anchors
   * @param action callback shared by all scans of this matcher
   * @return an immutable search plan
   * @throws IllegalArgumentException for expressions outside this grammar
   * @throws NullPointerException if either argument is null
   */
  public static LineMatcher compile(String expression, Action action) {
    Objects.requireNonNull(expression);
    Objects.requireNonNull(action);
    if (!expression.startsWith(PREFIX) || !expression.endsWith("$")) throw unsupported();
    String body = expression.substring(PREFIX.length(), expression.length() - 1);
    boolean loop = body.startsWith("(");
    int first = loop ? 1 : 0;
    int gap = body.indexOf(GAP, first);
    if (gap <= first) throw unsupported();
    String token = body.substring(first, gap);
    int end = gap + GAP.length();
    int count = loop ? loopCount(body, end) : repeatedCount(body, end);
    if (token.startsWith("[")) return choice(token, count, action);
    for (int i = 0; i < token.length(); i++) {
      if (!Character.isLetterOrDigit(token.charAt(i))) throw unsupported();
    }
    return new LineMatcher(token, (char) 0, count, action);
  }

  private static LineMatcher choice(String token, int count, Action action) {
    if (token.length() != 4 || token.charAt(3) != ']') throw unsupported();
    char a = token.charAt(1);
    char b = token.charAt(2);
    if (a == b || !Character.isLetterOrDigit(a) || !Character.isLetterOrDigit(b)) {
      throw unsupported();
    }
    return new LineMatcher(String.valueOf(a), b, count, action);
  }

  private static int repeatedCount(String body, int width) {
    if (body.length() % width != 0) throw unsupported();
    for (int pos = width; pos < body.length(); pos += width) {
      if (!body.regionMatches(pos, body, 0, width)) throw unsupported();
    }
    return body.length() / width;
  }

  private static int loopCount(String body, int pos) {
    if (!body.startsWith("){", pos) || !body.endsWith("}")) throw unsupported();
    int n = 0;
    for (int i = pos + 2; i < body.length() - 1; i++) {
      int digit = body.charAt(i) - '0';
      if (digit < 0 || digit > 9) throw unsupported();
      n = n * 10 + digit;
      if (n > MAX_COUNTED_REPETITION) throw unsupported();
    }
    if (n == 0) throw unsupported();
    return n;
  }

  private static IllegalArgumentException unsupported() {
    return new IllegalArgumentException("Expected a whole-line search such as (?m)^.*1.*1.*$");
  }

  /**
   * Report each matching line once in ascending order. The callback receives a buffer over the
   * entire input and a half-open UTF-16 range excluding the LF. A preceding CR belongs to the line.
   * A callback exception stops the scan and propagates immediately.
   *
   * @param text complete input, with or without a final LF
   * @throws NullPointerException if text is null
   */
  public void match(String text) {
    Buffer buffer = RMatch.stringBuffer(Objects.requireNonNull(text));
    int start = 0;
    while (start < text.length()) {
      int lf = text.indexOf('\n', start);
      int end = lf < 0 ? text.length() : lf;
      if (matches(text, start, end)) action.performMatch(buffer, start, end);
      if (lf < 0) break;
      start = lf + 1;
    }
  }

  private boolean matches(String text, int start, int end) {
    if (word.length() == 1) {
      int remaining = missing(text, start, end, word.charAt(0), count);
      // Both alternatives consume exactly one unit and cannot hit the same position.
      return remaining == 0
          || (alternative != 0 && missing(text, start, end, alternative, remaining) == 0);
    }
    // Taking each earliest occurrence leaves maximal room for subsequent non-overlapping hits.
    int next = start;
    for (int i = 0; i < count; i++) {
      int found = text.indexOf(word, next, end);
      if (found < 0) return false;
      next = found + word.length();
    }
    return true;
  }

  private static int missing(String text, int start, int end, char ch, int required) {
    int remaining = required;
    int pos = start;
    while (remaining > 0) {
      int found = text.indexOf(ch, pos, end);
      if (found < 0) break;
      pos = found + 1;
      remaining--;
    }
    return remaining;
  }
}
