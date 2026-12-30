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
package no.rmz.rmatch.suffix;

import java.util.ArrayList;
import java.util.Objects;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.RMatch;

/**
 * A compiled search for one or more dot-star segments competing with a one-unit alternative. For
 * example, {@code .*a.*b|x} reports the longest nonempty match at every eligible start. All
 * positions refer to UTF-16 units. The scanner shares suffix results across overlapping starts.
 */
public final class SuffixMatcher {
  private final Unit[] required;
  private final Unit alternative;
  private final Action action;

  private SuffixMatcher(Unit[] required, Unit alternative, Action action) {
    this.required = required;
    this.alternative = alternative;
    this.action = action;
  }

  /**
   * Compile a single expression for repeated string searches. Either branch may come first. One
   * branch consists of one or more repetitions of {@code .*} followed by a single atom in each
   * segment. The other branch is one atom. An atom is a literal ASCII letter, digit, space or one
   * of {@code =:,_/}, or a bracket class of those literals and ascending ranges, with optional
   * leading negation. Dot matches all units including line feeds.
   *
   * @param expression expression such as {@code .*[^A-Z]|[A-Z]}
   * @param action callback shared by all scans of this instance
   * @return the compiled matcher
   * @throws IllegalArgumentException for expressions outside this grammar
   * @throws NullPointerException if either argument is null
   */
  public static SuffixMatcher compile(String expression, Action action) {
    Objects.requireNonNull(expression);
    Objects.requireNonNull(action);
    int split = expression.indexOf('|');
    if (split <= 0 || split != expression.lastIndexOf('|') || split == expression.length() - 1) {
      throw unsupported();
    }
    boolean left = expression.startsWith(".*");
    Reader series =
        new Reader(left ? expression.substring(0, split) : expression.substring(split + 1));
    Reader single =
        new Reader(left ? expression.substring(split + 1) : expression.substring(0, split));
    Unit alternative = single.atom();
    if (single.more()) throw unsupported();
    var required = new ArrayList<Unit>();
    do {
      if (!series.take('.') || !series.take('*')) throw unsupported();
      required.add(series.atom());
    } while (series.more());
    return new SuffixMatcher(required.toArray(new Unit[0]), alternative, action);
  }

  /**
   * Deliver one longest span per matching start in ascending start order. An exception from the
   * action stops this scan and propagates to the caller. No scan state or input is retained.
   *
   * @param text complete string to scan
   * @throws NullPointerException if the text is null
   */
  public void match(String text) {
    Buffer buffer = RMatch.stringBuffer(Objects.requireNonNull(text));
    // The rightmost embedding maximizes every position simultaneously. Replacing a required
    // unit by a later one only creates more room for all earlier units. Thus its first unit
    // separates starts that share the furthest end from starts that have only the other arm.
    int last = required.length - 1;
    int through = required[last].previous(text, text.length());
    int end = through + 1;
    for (int k = last - 1; k >= 0 && through >= 0; k--) {
      through = required[k].previous(text, through);
    }
    for (int start = 0; start <= through; start++) {
      // Even if both arms match, the one-unit result cannot extend beyond this end.
      action.performMatch(buffer, start, end);
    }
    for (int start = through + 1; start < text.length(); start++) {
      if (alternative.accepts(text.charAt(start))) action.performMatch(buffer, start, start + 1);
    }
  }

  private record Unit(boolean[] members, boolean negate) {
    boolean accepts(char ch) {
      return (ch < members.length && members[ch]) != negate;
    }

    int previous(String text, int before) {
      for (int i = before - 1; i >= 0; i--) {
        if (accepts(text.charAt(i))) return i;
      }
      return -1;
    }
  }

  private static IllegalArgumentException unsupported() {
    return new IllegalArgumentException("Expected dot-star segments and a one-unit alternative");
  }

  // Restrict the parser to single-unit sets. Never reinterpret an unsupported escape or flag.
  private static final class Reader {
    private final String source;
    private int offset;

    Reader(String source) {
      this.source = source;
    }

    boolean more() {
      return offset < source.length();
    }

    boolean take(char expected) {
      if (!more() || source.charAt(offset) != expected) return false;
      offset++;
      return true;
    }

    private char literal() {
      if (!more()) throw unsupported();
      char c = source.charAt(offset++);
      if ((c >= 'a' && c <= 'z')
          || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9')
          || " =:,_/".indexOf(c) >= 0) return c;
      throw unsupported();
    }

    Unit atom() {
      boolean[] members = new boolean[128];
      if (!take('[')) {
        members[literal()] = true;
        return new Unit(members, false);
      }
      boolean negate = take('^');
      do {
        int low = literal();
        int high = take('-') ? literal() : low;
        if (low > high) throw unsupported();
        java.util.Arrays.fill(members, low, high + 1, true);
      } while (!take(']'));
      return new Unit(members, negate);
    }
  }
}
