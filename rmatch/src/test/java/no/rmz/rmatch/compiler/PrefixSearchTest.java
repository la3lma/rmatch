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

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.impls.RegexpImpl;
import no.rmz.rmatch.impls.TestMatchers;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.interfaces.RegexpFactory;
import org.junit.jupiter.api.Test;

final class PrefixSearchTest {
  private static final String PADDING = "~".repeat(65536);
  private static final List<String> RULES =
      List.of(
          "(mod|use) [a-z_][a-z0-9_]*::",
          "let (mut )?[a-z_][a-z0-9_]* =",
          "(std|core|self)::[a-z_][a-z0-9_]*::",
          "\\.([a-z_][a-z0-9_]*)\\(\\)",
          "(a|a|ab|abcd)",
          "a",
          "a[bB]c",
          "a\\d+!",
          "ab(cde)?",
          "x[0-9]{3}",
          "prefixLongerThanSixteen",
          "(foo|bar)\\(\\)");

  private static PrefixSearch compile(final List<String> patterns) throws RegexpParserException {
    final List<Regexp> regexps = new ArrayList<>();
    for (final String pattern : patterns) {
      final Regexp regexp = new RegexpImpl(pattern);
      regexp.setMyNDFANode(new NDFACompilerImpl().compile(regexp, null));
      regexps.add(regexp);
    }
    return PrefixSearch.compile(regexps);
  }

  @Test
  void repeatedSingletonTargetsStillConsumeTheClosureBudget() throws Exception {
    // The two plans have fewer than 128 states. Their transition targets
    // repeat for each ASCII letter, but each visit still counts.
    assertNotNull(compile(List.of("ab([a-z]){40}z", "aba")));
    assertNull(compile(List.of("ab([a-z]){63}z", "aba")));
  }

  @Test
  void declinesUnsupportedOrUnboundedPlans() throws RegexpParserException {
    assertNotNull(compile(RULES));
    assertNull(compile(List.of("abc")));
    assertNull(compile(Collections.nCopies(17, "x")));
    assertNull(PrefixSearch.compile(List.of(new RegexpImpl("x"), new RegexpImpl("y"))));
    for (final String pattern :
        List.of(
            "a?",
            "x.*",
            "x[^a]",
            "aé",
            "[a-ž]",
            "^x",
            "x$",
            "[a-z]a",
            "x(ab)*z",
            "a+a",
            "(a|b){6}",
            "x".repeat(129))) {
      assertNull(compile(List.of("else", pattern)), pattern);
    }
  }

  @Test
  void matchesTheGeneralEngineOnRepeatedScansAndPrefixCollisions() throws Exception {
    final List<String> expected = new ArrayList<>();
    final List<String> actual = new ArrayList<>();
    try (Matcher general =
            TestMatchers.newSingleMatcher(
                new NDFACompilerImpl()::compile, RegexpFactory.DEFAULT_REGEXP_FACTORY);
        Matcher fast = RMatch.newSingleMatcher()) {
      for (final String rule : RULES) {
        general.add(rule, (b, s, e) -> expected.add(rule + "@" + s + "-" + e));
        fast.add(rule, (b, s, e) -> actual.add(rule + "@" + s + "-" + e));
      }
      final String sample =
          "abc abcd abcdx aBc a42! x123 mod aa:: use _1:: let mut = let mut fn0 = "
              + "std::core::self::x:: .len() foo() bar() prefixLongerThanSixteen 🐈 ábc aâc ";
      for (final String text :
          List.of(
              sample,
              sample + PADDING + "abc",
              PADDING + sample + "a",
              "let " + "q".repeat(65537) + " =",
              PADDING + "abcd",
              "")) {
        actual.clear();
        expected.clear();
        general.match(RMatch.stringBuffer(text));
        fast.match(RMatch.stringBuffer(text));
        Collections.sort(expected);
        Collections.sort(actual);
        assertEquals(expected, actual);
      }
    }
  }

  @Test
  void keepsOverlapsAndLongestEndsAfterCallbackFailure() throws Exception {
    final List<String> hits = new ArrayList<>();
    final boolean[] abort = {true};
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      final Action action =
          (b, s, e) -> {
            if (abort[0]) {
              abort[0] = false;
              throw new IllegalStateException("stop");
            }
            hits.add(s + "-" + e);
          };
      matcher.add("(aba|ababa|aba)", action);
      matcher.add("(aba|ababa|aba)", (b, s, e) -> hits.add(s + "-" + e));
      matcher.add("aba", (b, s, e) -> hits.add("b" + s + "-" + e));
      final var input = RMatch.stringBuffer("abababa" + PADDING);
      assertThrows(IllegalStateException.class, () -> matcher.match(input));
      hits.clear();
      matcher.match(input);
      Collections.sort(hits);
      assertEquals(List.of("0-5", "0-5", "2-7", "2-7", "4-7", "4-7", "b0-3", "b2-5", "b4-7"), hits);
    }
  }
}
