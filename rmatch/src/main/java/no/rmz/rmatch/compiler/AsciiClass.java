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

import no.rmz.rmatch.RegexpParserException;

/** Emit a named ASCII class as disjoint inclusive ranges inside the current character set. */
final class AsciiClass {
  private AsciiClass() {}

  // Each adjacent pair is a closed interval. Keep intervals sorted for complementing a
  // single member of a union, independently of any negation on the enclosing bracket.
  private static String ranges(final String name, final boolean fold) throws RegexpParserException {
    return switch (name) {
      case "alnum" -> "09AZaz";
      case "alpha" -> "AZaz";
      case "ascii" -> "\0\177";
      case "blank" -> "\t\t  ";
      case "cntrl" -> "\0\037\177\177";
      case "digit" -> "09";
      case "graph" -> "!~";
      case "lower" -> fold ? "AZaz" : "az";
      case "print" -> " ~";
      case "punct" -> "!/:@" + "[`" + "{~";
      case "space" -> "\t\r  ";
      case "upper" -> fold ? "AZaz" : "AZ";
      case "word" -> "09AZ__az";
      case "xdigit" -> "09AFaf";
      default -> throw new RegexpParserException("Unknown POSIX character class");
    };
  }

  static void add(
      final AbstractRegexBuilder builder,
      final String name,
      final boolean fold,
      final boolean negative)
      throws RegexpParserException {
    final String pairs = ranges(name, fold);
    int cursor = 0;
    for (int i = 0; i < pairs.length(); i += 2) {
      final char start = pairs.charAt(i);
      final char end = pairs.charAt(i + 1);
      if (!negative) {
        builder.addRangeToCharSet(start, end);
      } else if (cursor < start) {
        builder.addRangeToCharSet((char) cursor, (char) (start - 1));
      }
      cursor = end + 1;
    }
    if (negative) {
      builder.addRangeToCharSet((char) cursor, Character.MAX_VALUE);
    }
  }
}
