/**
 * Copyright 2026. Bjørn Remseth (rmz@rmz.no).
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
package no.rmz.rmatch.compiler;

import java.util.HashSet;
import java.util.Set;
import no.rmz.rmatch.RegexpParserException;

/**
 * Compile record-presence syntax into ordinary rmatch atoms. Only registration parses source text.
 * All matching still runs on the existing automaton.
 */
public final class RecordRuleCompiler {
  private static final int MAX_DEPTH = 64;
  private static final int MAX_SOURCE = 16384;
  private static final int MAX_EXPANSION = 100000;
  private final String expression;
  private final StringSource src;
  private final Set<String> names = new HashSet<>();
  private boolean fold;

  private RecordRuleCompiler(final String expression) {
    this.expression = expression;
    src = new StringSource(expression);
  }

  /** Translate a single ASCII presence query, rejecting unsupported syntax before registration. */
  public static String translate(final String expression) throws RegexpParserException {
    if (expression.length() > MAX_SOURCE || expression.chars().anyMatch(c -> c >= 128)) {
      throw new RegexpParserException(
          "Expected an ASCII rule of at most " + MAX_SOURCE + " characters");
    }
    final RecordRuleCompiler parser = new RecordRuleCompiler(expression);
    final Part result = parser.alternatives(0);
    if (parser.src.hasNext()) throw parser.error("Unexpected ')'");
    if (!result.consumes) throw parser.error("Rule may match empty text");
    return result.search;
  }

  // 'search' is valid at the left edge of an unanchored presence query only.
  // 'consumes' means every successful path reads at least one character.
  private record Part(String full, String search, boolean consumes, int cost) {
    static Part atom(final String text, final boolean consumes) {
      return new Part(text, text, consumes, 1);
    }
  }

  private Part alternatives(final int depth) throws RegexpParserException {
    final StringBuilder full = new StringBuilder();
    final StringBuilder search = new StringBuilder();
    boolean consumes = true;
    int cost = 0;
    do {
      final Part branch = sequence(depth);
      if (!full.isEmpty()) {
        full.append('|');
        search.append('|');
      }
      full.append(branch.full);
      search.append(branch.search);
      consumes &= branch.consumes;
      cost = checked(cost + branch.cost);
    } while (take('|'));
    return new Part(full.toString(), search.toString(), consumes, cost);
  }

  private Part sequence(final int depth) throws RegexpParserException {
    final StringBuilder full = new StringBuilder();
    final StringBuilder search = new StringBuilder();
    boolean consumes = false;
    int cost = 0;
    while (src.hasNext() && src.peek() != ')' && src.peek() != '|') {
      final char ch = src.next();
      final Part atom = atom(ch, depth);
      if (atom == null) continue; // A flag directive has no matching atom.
      final Part part = ch == '(' || atom.consumes ? quantify(atom) : atom;
      full.append(part.full);
      // If P always permits the empty string, PQ occurs iff Q occurs. An assertion is
      // conditional, so it ends the removable prefix even though it consumes nothing.
      search.append(search.isEmpty() ? part.search : part.full);
      consumes |= part.consumes;
      cost = checked(cost + part.cost);
    }
    if (full.isEmpty()) throw error("Empty branch");
    final String text = full.toString();
    return new Part(text, search.isEmpty() ? text : search.toString(), consumes, cost);
  }

  private Part atom(final char ch, final int depth) throws RegexpParserException {
    return switch (ch) {
      case '(' -> group(depth);
      case '[' -> Part.atom(RecordClass.bracket(src, fold), true);
      case '^', '$' -> Part.atom(String.valueOf(ch), false);
      case '.' -> Part.atom(".", true);
      case '\\' -> {
        if (take('A')) yield Part.atom("^", false);
        if (take('z')) yield Part.atom("$", false);
        if (take('b')) yield Part.atom("\\b", false);
        if (take('B')) yield Part.atom("\\B", false);
        yield Part.atom(RecordClass.escape(src, fold), true);
      }
      case '*', '+', '?', '{' -> throw error("Unexpected metacharacter");
      default -> Part.atom(RecordClass.literal(ch, fold), true);
    };
  }

  private Part group(final int depth) throws RegexpParserException {
    if (depth >= MAX_DEPTH) throw error("Too many nested groups");
    final boolean outer = fold;
    if (take('?') && !take(':')) {
      if (take('P') || Character.valueOf('<').equals(src.peek())) {
        captureName();
      } else {
        flags();
        if (take(')')) return null;
        expect(':');
      }
    }
    final Part body = alternatives(depth + 1);
    expect(')');
    fold = outer;
    return new Part(
        "(?:" + body.full + ")", "(?:" + body.search + ")", body.consumes, checked(body.cost + 1));
  }

  private void captureName() throws RegexpParserException {
    expect('<');
    final StringBuilder name = new StringBuilder();
    while (src.hasNext() && (src.peek() == '_' || Character.isLetterOrDigit(src.peek()))) {
      name.append(src.next());
    }
    if (name.isEmpty()) throw error("Missing group name");
    expect('>');
    if (!names.add(name.toString())) throw error("Duplicate group name");
  }

  // Dot already matches every character of an LF-free record.
  private void flags() throws RegexpParserException {
    boolean enable = true;
    boolean seen = false;
    while (src.hasNext()) {
      if (take('i')) {
        fold = enable;
      } else if (enable && take('-')) {
        enable = false;
        seen = false;
        continue;
      } else if (!take('s')) {
        break;
      }
      seen = true;
    }
    if (!seen) throw error("Unsupported group or flag");
  }

  private Part quantify(final Part atom) throws RegexpParserException {
    final int start = src.getIndex();
    final int min;
    int copies = 1;
    if (take('{')) {
      min = number();
      int max = min;
      if (take(',')) max = Character.valueOf('}').equals(src.peek()) ? -1 : number();
      expect('}');
      if (max == 0 || (max >= 0 && max < min)) throw error("Unsupported repetition bounds");
      copies = max < 0 ? min + 1 : max;
    } else if (take('*') || take('?')) {
      min = 0;
    } else if (take('+')) {
      min = 1;
    } else {
      return atom;
    }
    final String suffix = expression.substring(start, src.getIndex());
    take('?'); // A lazy suffix changes priority, never the existence of a match.
    // A repeated group must retain its complete body, even on the left edge.
    final String text = atom.full + suffix;
    return new Part(
        text, min == 0 ? "" : text, min != 0 && atom.consumes, checked(atom.cost * copies));
  }

  private int number() throws RegexpParserException {
    final int start = src.getIndex();
    int value = 0;
    while (src.hasNext() && Character.isDigit(src.peek())) {
      if (src.getIndex() > start && value == 0) throw error("Leading zero in repetition");
      value = value * 10 + src.next() - '0';
      if (value > 1000) throw error("Repetition exceeds 1000");
    }
    if (src.getIndex() == start) throw error("Missing repetition count");
    return value;
  }

  private int checked(final int cost) throws RegexpParserException {
    if (cost > MAX_EXPANSION) throw error("Expanded rule is too large");
    return cost;
  }

  private boolean take(final char ch) {
    if (!src.hasNext() || src.peek() != ch) return false;
    src.next();
    return true;
  }

  private void expect(final char ch) throws RegexpParserException {
    if (!take(ch)) throw error("Expected '" + ch + "'");
  }

  private RegexpParserException error(final String reason) {
    return new RegexpParserException(reason + " at offset " + src.getIndex());
  }
}
