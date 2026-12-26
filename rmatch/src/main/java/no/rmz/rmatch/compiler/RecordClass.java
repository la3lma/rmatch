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

import java.util.BitSet;
import java.util.HexFormat;
import no.rmz.rmatch.RegexpParserException;

/** Translate one ASCII record character into a single rmatch atom. */
final class RecordClass {
  private static final int ASCII = 128;
  private static final int CLASS = -1;

  private RecordClass() {}

  static String literal(final char ch, final boolean fold) {
    if (ch >= ASCII) throw new IllegalArgumentException("Expected an ASCII literal");
    if (fold && Character.isLetter(ch)) {
      return "[" + Character.toUpperCase(ch) + Character.toLowerCase(ch) + "]";
    }
    return quote(ch, "\\.^$|?*+()[]{}");
  }

  /** The caller consumed the backslash and handled any assertions. */
  static String escape(final StringSource src, final boolean fold) throws RegexpParserException {
    final BitSet chars = new BitSet(ASCII);
    final int ch = escaped(src, chars);
    return ch == CLASS ? emit(chars) : literal((char) ch, fold);
  }

  /** Read through the closing bracket. A leading ']' is itself a member. */
  static String bracket(final StringSource src, final boolean fold) throws RegexpParserException {
    final boolean negative = take(src, '^');
    final BitSet chars = new BitSet(ASCII);
    do {
      final int start = member(src, fold, chars);
      if (start == CLASS) continue;
      int end = start;
      if (take(src, '-')) {
        if (Character.valueOf(']').equals(src.peek())) {
          chars.set('-');
        } else {
          end = member(src, fold, chars);
          if (end == CLASS || end < start) {
            throw new RegexpParserException("Invalid character range");
          }
        }
      }
      chars.set(start, end + 1);
    } while (!take(src, ']'));

    // Fold the entire interval, including mixed ranges such as [@-B], before negating.
    if (fold) {
      for (char c = 'A'; c <= 'Z'; c++) {
        final char lower = Character.toLowerCase(c);
        if (chars.get(c) || chars.get(lower)) {
          chars.set(c);
          chars.set(lower);
        }
      }
    }
    if (negative) chars.flip(0, ASCII);
    return emit(chars);
  }

  /** Return a literal endpoint, or CLASS after adding a whole class to the union. */
  private static int member(final StringSource src, final boolean fold, final BitSet chars)
      throws RegexpParserException {
    final char ch = read(src);
    if (ch == '\\') return escaped(src, chars);
    if (ch != '[' || !take(src, ':')) return ch;
    final boolean negative = take(src, '^');
    final StringBuilder name = new StringBuilder();
    while (!take(src, ':')) {
      final char c = read(src);
      if (c < 'a' || c > 'z') throw new RegexpParserException("Malformed POSIX class");
      name.append(c);
    }
    if (!take(src, ']')) throw new RegexpParserException("Missing ']' in POSIX class");
    add(chars, AsciiClass.ranges(name.toString(), fold), negative);
    return CLASS;
  }

  private static int escaped(final StringSource src, final BitSet chars)
      throws RegexpParserException {
    final char ch = read(src);
    final String pairs =
        switch (ch) {
          case 'd', 'D' -> AsciiClass.ranges("digit", false);
          case 'w', 'W' -> AsciiClass.ranges("word", false);
          // RE2's \s excludes vertical tab, unlike [:space:].
          case 's', 'S' -> "\t\n\f\r  ";
          default -> null;
        };
    if (pairs != null) {
      add(chars, pairs, Character.isUpperCase(ch));
      return CLASS;
    }
    return switch (ch) {
      case 'a' -> 7;
      case 'f' -> '\f';
      case 'n' -> '\n';
      case 'r' -> '\r';
      case 't' -> '\t';
      case 'v' -> 11;
      case 'x' -> {
        final int hi = Character.digit(read(src), 16);
        final int lo = Character.digit(read(src), 16);
        if (hi < 0 || hi > 7 || lo < 0) throw new RegexpParserException("Invalid ASCII hex escape");
        yield 16 * hi + lo;
      }
      default -> {
        if (Character.isLetterOrDigit(ch)) {
          throw new RegexpParserException("Unsupported escape '\\" + ch + "'");
        }
        yield ch;
      }
    };
  }

  private static void add(final BitSet chars, final String pairs, final boolean negative) {
    final BitSet part = new BitSet(ASCII);
    for (int i = 0; i < pairs.length(); i += 2) {
      part.set(pairs.charAt(i), pairs.charAt(i + 1) + 1);
    }
    if (negative) part.flip(0, ASCII);
    chars.or(part);
  }

  private static char read(final StringSource src) throws RegexpParserException {
    if (!src.hasNext()) throw new RegexpParserException("Unterminated class or escape");
    final char ch = src.next();
    if (ch >= ASCII) throw new RegexpParserException("Expected an ASCII character");
    return ch;
  }

  private static boolean take(final StringSource src, final char ch) {
    if (!src.hasNext() || src.peek() != ch) return false;
    src.next();
    return true;
  }

  private static String emit(final BitSet chars) throws RegexpParserException {
    final int size = chars.cardinality();
    if (size == 0) throw new RegexpParserException("Empty ASCII character class");
    if (size == ASCII) return ".";
    if (size == 1) return literal((char) chars.nextSetBit(0), false);
    final String positive = ranges(chars, "[");
    chars.flip(0, ASCII);
    final String negative = ranges(chars, "[^");
    return positive.length() <= negative.length() ? positive : negative;
  }

  private static String ranges(final BitSet chars, final String prefix) {
    final StringBuilder out = new StringBuilder(prefix);
    int start = chars.nextSetBit(0);
    while (start >= 0) {
      final int end = chars.nextClearBit(start) - 1;
      out.append(quote((char) start, "\\[]^-"));
      if (end > start + 1) out.append('-');
      if (end > start) out.append(quote((char) end, "\\[]^-"));
      start = chars.nextSetBit(end + 1);
    }
    return out.append(']').toString();
  }

  private static String quote(final char ch, final String special) {
    if (ch < ' ' || ch == 127) return "\\x" + HexFormat.of().toHexDigits((byte) ch);
    return special.indexOf(ch) >= 0 ? "\\" + ch : String.valueOf(ch);
  }
}
