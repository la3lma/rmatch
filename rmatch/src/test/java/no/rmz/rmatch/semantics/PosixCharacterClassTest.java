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
package no.rmz.rmatch.semantics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

/** POSIX named classes inside bracket expressions, exercised through the public matcher API. */
public class PosixCharacterClassTest {

  private static Set<String> matchesOf(final String pattern, final String input)
      throws RegexpParserException {
    final Set<String> found = new TreeSet<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(pattern, (b, start, end) -> found.add(b.getString(start, end)));
      matcher.match(RMatch.stringBuffer(input));
    }
    return found;
  }

  @Test
  void countedClassConsumesBothClosingBrackets() throws Exception {
    final String pattern = "id=[[:alnum:]]{14};";
    final String valid = "id=Ab12Cd34Ef56Gh;";
    final String input = "id=Ab12Cd34Ef56G; " + valid + " id=Ab12Cd34Ef56G_; id=Ab12Cd34Ef56Gh7;";
    assertEquals(Set.of(valid), matchesOf(pattern, input));
    // A premature class close would apply {14} to a literal ']' after the 'a'.
    assertEquals(Set.of(), matchesOf(pattern, "id=a" + "]".repeat(14) + ";"));
  }

  @Test
  void namedClassesHaveAsciiMembership() throws Exception {
    assertAsciiClass("alnum", "\\p{Alnum}");
    assertAsciiClass("alpha", "\\p{Alpha}");
    assertAsciiClass("ascii", "\\p{ASCII}");
    assertAsciiClass("blank", "\\p{Blank}");
    assertAsciiClass("cntrl", "\\p{Cntrl}");
    assertAsciiClass("digit", "\\p{Digit}");
    assertAsciiClass("graph", "\\p{Graph}");
    assertAsciiClass("lower", "\\p{Lower}");
    assertAsciiClass("print", "\\p{Print}");
    assertAsciiClass("punct", "\\p{Punct}");
    assertAsciiClass("space", "\\p{Space}");
    assertAsciiClass("upper", "\\p{Upper}");
    assertAsciiClass("word", "\\w");
    assertAsciiClass("xdigit", "\\p{XDigit}");
  }

  private static void assertAsciiClass(final String name, final String javaPattern)
      throws RegexpParserException {
    final Pattern reference = Pattern.compile(javaPattern);
    final Set<String> expected = new TreeSet<>();
    final StringBuilder input = new StringBuilder();
    for (char c = 0; c < 128; c++) {
      input.append(c);
      final String member = String.valueOf(c);
      if (reference.matcher(member).matches()) {
        expected.add(member);
      }
    }
    input.append("\u0080éΩ٣\u2003");
    assertEquals(expected, matchesOf("[[:" + name + ":]]", input.toString()), name);
  }

  @Test
  void caseInsensitiveFlagFoldsLowerAndUpper() throws Exception {
    for (String pattern : Set.of("(?i)[[:lower:]]", "(?i)[[:upper:]]")) {
      assertEquals(Set.of("a", "Z"), matchesOf(pattern, "aZ9_"), pattern);
    }
  }

  @Test
  void namedClassesCombineWithOtherMembersAndOuterNegation() throws Exception {
    final String input = "_1XyZ! ";
    assertEquals(Set.of("_", "1", "X", "y", " "), matchesOf("[_[:digit:]A-X[:blank:]y]", input));
    assertEquals(Set.of("Z", "!"), matchesOf("[^_[:digit:]A-X[:blank:]y]", input));
  }

  @Test
  void edgeHyphensRemainLiteral() throws Exception {
    for (String pattern : Set.of("[-[:digit:]]", "[[:digit:]-]")) {
      assertEquals(Set.of("-", "7"), matchesOf(pattern, "-a7"), pattern);
    }
  }

  @Test
  void escapedOpeningBracketBeforeColonRemainsLiteral() throws Exception {
    assertEquals(Set.of("[", ":"), matchesOf("[\\[:]", "[:a]"));
  }

  @Test
  void malformedClassOrNamedRangeEndpointFailsAtRegistration() {
    for (String pattern :
        Set.of("[[:unknown:]]", "[[::]]", "[[:digit]]", "[[:digit:]", "[a-[:digit:]]")) {
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        assertThrows(
            RegexpParserException.class, () -> matcher.add(pattern, (b, s, e) -> {}), pattern);
      }
    }
  }

  @Test
  void negatedMembersAreComplementedBeforeTheUnion() throws Exception {
    assertEquals(Set.of("x", " ", "5", "ø"), matchesOf("[[:^digit:]5]", "x 56ø"));
    assertEquals(Set.of("Z", "a"), matchesOf("(?i)[^[:^lower:]]", "Za_1"));
    assertEquals(Set.of("Ω", "7", " "), matchesOf("[\\S ]", "Ω7 \n"));
    assertEquals(Set.of("9", "_"), matchesOf("[^\\D]|[a_]", "9_"));
    assertEquals(Set.of("a", "!", "Ω"), matchesOf("[\\Wa]", "a!Ω1"));
  }

  @Test
  void hexadecimalBytesAndEscapedPunctuationAreSingleMembers() throws Exception {
    assertEquals(Set.of("aZ"), matchesOf("\\x61[\\x41-\\x5a]", "aZa0"));
    assertEquals(Set.of("@@"), matchesOf("\\x40{2}", "@@"));
    assertEquals(Set.of("`", "?", "|", "/"), matchesOf("[\\x60\\?\\|\\/]", "`?|/"));
    assertEquals(Set.of("/#"), matchesOf("\\/\\#", "/#"));
    for (String pattern : Set.of("\\x", "\\x5", "[\\xZZ]", "[a-\\xGG]", "\\x１0", "[[:^:]]")) {
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        assertThrows(
            RegexpParserException.class, () -> matcher.add(pattern, (b, s, e) -> {}), pattern);
      }
    }
  }
}
