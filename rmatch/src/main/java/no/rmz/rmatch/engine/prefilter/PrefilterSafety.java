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
package no.rmz.rmatch.engine.prefilter;

/**
 * Conservative safety checks for prefilter hints.
 *
 * <p>These guards prefer correctness over aggressive filtering. A hint is considered safe only when
 * it is a prefix-aligned literal for the regex, and the regex does not contain alternation.
 */
public final class PrefilterSafety {
  /**
   * Determine if a literal hint is safe to use for start-position filtering.
   *
   * @param regex source regex
   * @param hint extracted literal hint
   * @return true if the hint can be safely used for candidate start filtering
   */
  public static boolean isSafeHint(final String regex, final LiteralHint hint) {
    if (regex == null || hint == null) {
      return false;
    }
    // Alternation means no single literal is guaranteed to appear in every match path.
    if (regex.indexOf('|') >= 0) {
      return false;
    }
    // We only trust literal prefixes with a stable zero offset in matched text.
    final int expectedPrefixOffset = regex.startsWith("^") ? 1 : 0;
    return hint.offsetInRegex() == expectedPrefixOffset
        && hint.literalOffsetInMatch() == 0
        && (regex.indexOf('\\') < 0 || isPlainPrefix(regex, hint.literal(), expectedPrefixOffset))
        && !prefixCanMatchWithoutLastHintChar(regex, hint);
  }

  // Only escaped patterns can produce decoded hints. Keep plain dictionaries on the fast path.
  // Extraction decodes escapes, then locates the result using indexOf on the source.
  // A decoded suffix can coincide with syntax at the start, and a decoded escape can
  // have a different length. Only a plain prefix makes the quantifier offset reliable.
  private static boolean isPlainPrefix(final String regex, final String literal, final int offset) {
    if (!regex.startsWith(literal, offset)) return false;
    for (int i = 0; i < literal.length(); i++) {
      if ("\\.^$|?*+()[]{}".indexOf(literal.charAt(i)) >= 0) return false;
    }
    return true;
  }

  private static boolean prefixCanMatchWithoutLastHintChar(
      final String regex, final LiteralHint hint) {
    final int quantifierIndex = hint.offsetInRegex() + hint.literal().length();
    if (quantifierIndex >= regex.length()) {
      return false;
    }

    final char quantifier = regex.charAt(quantifierIndex);
    if (quantifier == '?' || quantifier == '*') {
      return true;
    }
    return quantifier == '{' && countedQuantifierAllowsZero(regex, quantifierIndex);
  }

  private static boolean countedQuantifierAllowsZero(final String regex, final int openBrace) {
    final int closeBrace = regex.indexOf('}', openBrace + 1);
    if (closeBrace < 0) {
      return false;
    }

    final String body = regex.substring(openBrace + 1, closeBrace).trim();
    if (body.isEmpty()) {
      return false;
    }

    final int comma = body.indexOf(',');
    final String lowerBound = (comma >= 0 ? body.substring(0, comma) : body).trim();
    try {
      return Integer.parseInt(lowerBound) == 0;
    } catch (NumberFormatException ignored) {
      return false;
    }
  }

  private PrefilterSafety() {}
}
