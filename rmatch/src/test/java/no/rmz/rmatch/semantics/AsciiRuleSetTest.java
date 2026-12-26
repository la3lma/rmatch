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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import no.rmz.rmatch.AsciiRuleSet;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

/** Rule presence on individual ASCII records, exercised through the public API. */
public class AsciiRuleSetTest {

  private static BitSet ids(final int... indices) {
    final BitSet result = new BitSet();
    for (final int index : indices) {
      result.set(index);
    }
    return result;
  }

  @Test
  void nestedFlagsRestoreTheEnclosingCaseMode() throws Exception {
    try (AsciiRuleSet rules = AsciiRuleSet.compile(List.of("^(?i:ab(?-i:X)c)D$"))) {
      assertEquals(ids(0), rules.matchingRules("ABXCD"));
      assertEquals(ids(), rules.matchingRules("ABxCD"));
      assertEquals(ids(), rules.matchingRules("ABXCd"));
    }
  }

  @Test
  void namedGroupAndLazyCountRespectBothRecordEnds() throws Exception {
    try (AsciiRuleSet rules = AsciiRuleSet.compile(List.of("^(?P<num>[0-9]{2,4}?)\\z"))) {
      assertEquals(ids(0), rules.matchingRules("12"));
      assertEquals(ids(0), rules.matchingRules("1234"));
      for (final String text : List.of("1", "12345", "x12", "12\r")) {
        assertEquals(ids(), rules.matchingRules(text), text);
      }
    }
  }

  @Test
  void whitespaceAndClassUnionsUseAsciiMembership() throws Exception {
    try (AsciiRuleSet rules =
        AsciiRuleSet.compile(List.of("\\s", "[[:space:]]", "[\\S ]", "[_[:digit:]A-C]"))) {
      assertEquals(ids(1, 2), rules.matchingRules("\u000b"));
      assertEquals(ids(0, 1), rules.matchingRules("\t"));
      assertEquals(ids(0, 1, 2), rules.matchingRules(" "));
      for (final String text : List.of("_", "4", "B")) {
        assertEquals(ids(2, 3), rules.matchingRules(text), text);
      }
      assertEquals(ids(2), rules.matchingRules("D"));
    }
  }

  @Test
  void optionalPrefixesAfterAssertionsMustStillConsumeInput() throws Exception {
    try (AsciiRuleSet rules = AsciiRuleSet.compile(List.of("^x?cat$", "\\bx?cat\\b"))) {
      assertEquals(ids(0, 1), rules.matchingRules("cat"));
      assertEquals(ids(0, 1), rules.matchingRules("xcat"));
      assertEquals(ids(1), rules.matchingRules("!xcat!"));
      assertEquals(ids(), rules.matchingRules("xxcat"));
      assertEquals(ids(), rules.matchingRules("xcatnip"));
    }
  }

  @Test
  void leadingOptionalRepetitionsPreserveBothAlternatives() throws Exception {
    try (AsciiRuleSet rules = AsciiRuleSet.compile(List.of("a{0,3}cat|b*dog"))) {
      for (final String text : List.of("!cat", "aaacat", "!dog", "bbdog")) {
        assertEquals(ids(0), rules.matchingRules(text), text);
      }
      assertEquals(ids(), rules.matchingRules("aaabbb"));
      assertEquals(ids(), rules.matchingRules(""));
    }
  }

  @Test
  void duplicateRulesHaveDistinctIdsAndResultsAreIndependent() throws Exception {
    try (AsciiRuleSet rules = AsciiRuleSet.compile(List.of("cat", "dog", "cat"))) {
      assertTrue(rules.disabledRules().isEmpty());
      final BitSet first = rules.matchingRules("cat cat");
      assertEquals(ids(1), rules.matchingRules("dog"));
      assertEquals(ids(0, 2), first);
      first.clear();
      assertEquals(ids(0, 2), rules.matchingRules("cat"));
    }
  }

  @Test
  void unsupportedRulesFailStrictCompilationAndRetainTheirIndicesWhenSkipped() throws Exception {
    for (final String pattern : List.of("(a)\\1", "(?=b)b", "(?<=b)c", "[abc", "^$", "\\b", "a*")) {
      final List<String> patterns = List.of("cat", pattern, "dog");
      assertThrows(RegexpParserException.class, () -> AsciiRuleSet.compile(patterns), pattern);
      try (AsciiRuleSet rules = AsciiRuleSet.compileSupported(patterns)) {
        assertEquals(Set.of(1), rules.disabledRules().keySet(), pattern);
        assertThrows(UnsupportedOperationException.class, () -> rules.disabledRules().clear());
        assertEquals(ids(0, 2), rules.matchingRules("cat dog"), pattern);
      }
    }
  }

  @Test
  void invalidRecordsAndUseAfterCloseAreRejected() throws Exception {
    final AsciiRuleSet rules = AsciiRuleSet.compile(List.of("cat"));
    try (rules) {
      assertThrows(IllegalArgumentException.class, () -> rules.matchingRules("cat\n"));
      assertThrows(IllegalArgumentException.class, () -> rules.matchingRules("cat\u0080"));
      assertEquals(ids(0), rules.matchingRules("cat"));
    }
    assertThrows(IllegalStateException.class, () -> rules.matchingRules("cat"));
  }

  @Test
  void literalClosingBracesAndScopedDotAreConsumed() throws Exception {
    try (AsciiRuleSet rules =
        AsciiRuleSet.compile(List.of("\\{\\{(?s:.){1,3}?}}", "\\A(?<n>\\d+)\\z"))) {
      assertEquals(ids(0), rules.matchingRules("{{abc}}"));
      assertEquals(ids(), rules.matchingRules("{{abcd}}"));
      assertEquals(ids(1), rules.matchingRules("12"));
    }
  }

  @Test
  void repeatedGroupsRetainOptionalPartsInsideLaterCopies() throws Exception {
    try (AsciiRuleSet rules = AsciiRuleSet.compile(List.of("(?:x?cat){2}", "(?:a?cat|b*dog)!"))) {
      assertEquals(ids(0, 1), rules.matchingRules("catxcat!"));
      assertEquals(ids(1), rules.matchingRules("!dog!"));
    }
  }

  @Test
  void classFoldingPrecedesNegation() throws Exception {
    try (AsciiRuleSet rules =
        AsciiRuleSet.compile(List.of("(?i)[^@-B]", "(?i)[[:^lower:]]", "[]-]", "[\\s\\S]"))) {
      assertEquals(ids(3), rules.matchingRules("b"));
      assertEquals(ids(0, 3), rules.matchingRules("C"));
      assertEquals(ids(0, 1, 2, 3), rules.matchingRules("]-"));
    }
  }

  @Test
  void invalidRulesDoNotDisappearDuringPrefixRemoval() throws Exception {
    final List<String> bad =
        List.of(
            "(?P<x>a)|(?P<x>b)",
            "x{2,1}?ok",
            "x{0,1001}ok",
            "(?:x{500}){500}ok",
            "[a-\\d]",
            "\\x80",
            "a++b",
            "a{2}*b",
            "(?i-:x)",
            "x".repeat(16385),
            "(".repeat(65) + "x" + ")".repeat(65));
    try (AsciiRuleSet rules = AsciiRuleSet.compileSupported(bad)) {
      assertEquals(bad.size(), rules.disabledRules().size());
      assertEquals(ids(), rules.matchingRules("ok"));
    }
  }

  @Test
  void handlesEmptyCatalogAndEquivalentlyTranslatedRules() throws Exception {
    try (AsciiRuleSet empty = AsciiRuleSet.compile(List.of())) {
      assertEquals(ids(), empty.matchingRules("abc"));
      assertThrows(IllegalArgumentException.class, () -> empty.matchingRules("bad\nrecord"));
    }
    try (AsciiRuleSet rules =
        AsciiRuleSet.compile(List.of("x*cat", "cat", "cat", "cat+?", "cat+"))) {
      assertEquals(ids(0, 1, 2, 3, 4), rules.matchingRules("cat"));
    }
  }

  @Test
  void exampleReportsBothRules() throws Exception {
    try (var rules =
        AsciiRuleSet.compile(List.of("(?i:warn|error) +[0-9]{2,4}?", "^(?P<key>[a-z]+)="))) {
      assertEquals(ids(0, 1), rules.matchingRules("status=ERROR 42"));
    }
  }

  @Test
  void overlappingStartsRetainEveryRuleAndEveryDuplicate() throws Exception {
    try (var rules =
        AsciiRuleSet.compile(List.of("ab", "aba", "ba", "bab", "^aba$", "ba", "(?:ab|a)+b$"))) {
      for (int pass = 0; pass < 3; pass++) {
        assertEquals(ids(0, 1, 2, 4, 5), rules.matchingRules("aba"));
        assertEquals(ids(0, 1, 2, 3, 5, 6), rules.matchingRules("abab"));
        assertEquals(ids(0, 6), rules.matchingRules("ab"));
        assertEquals(ids(), rules.matchingRules("a"));
        assertEquals(ids(), rules.matchingRules("b"));
      }
    }
  }

  @Test
  void transitionKeysDistinguishWordNonwordAndRecordBoundaries() throws Exception {
    try (var rules =
        AsciiRuleSet.compile(
            List.of("^x", "x$", "\\bx\\b", "\\Bx\\B", "x\\B", "\\bx", "x\\b", "x$\\b", "(a?)*x"))) {
      for (int pass = 0; pass < 2; pass++) {
        assertEquals(ids(0, 1, 2, 5, 6, 7, 8), rules.matchingRules("x"));
        assertEquals(ids(3, 4, 8), rules.matchingRules("axa"));
        assertEquals(ids(2, 5, 6, 8), rules.matchingRules("!x!"));
        assertEquals(ids(1, 6, 7, 8), rules.matchingRules("ax"));
        assertEquals(ids(0, 4, 5, 8), rules.matchingRules("xa"));
        assertEquals(ids(), rules.matchingRules(""));
      }
    }
  }

  @Test
  void matchesRemainExactBeyondTheSubsetCacheBudget() throws Exception {
    // Each possible 15-bit suffix activates a different subset of the counted repetition.
    try (var rules = AsciiRuleSet.compile(List.of("1[01]{14}$", "0[01]{14}$", "10!$"))) {
      for (int i = 0; i < 32768; i++) {
        final String text = Integer.toBinaryString(32768 | i).substring(1);
        assertEquals(ids(i < 16384 ? 1 : 0), rules.matchingRules(text));
      }
      assertEquals(ids(2), rules.matchingRules("111111111111110!"));
      assertEquals(ids(0), rules.matchingRules("111111111111111"));
      assertEquals(ids(), rules.matchingRules("1"));
    }
  }

  @Test
  void invalidCharactersCannotReachTheTransitionTableOrLeakPartialMatches() throws Exception {
    try (var set =
        AsciiRuleSet.compile(List.of("abc", "abc$", "\\x00", "\\x7f", "\\r", "a{200}b$"))) {
      for (String bad : List.of("\n", "\u0080", "\u0101", "\uffff")) {
        for (String prefix : List.of("", "abc!", "a".repeat(200))) {
          assertThrows(IllegalArgumentException.class, () -> set.matchingRules(prefix + bad + "b"));
          assertEquals(ids(), set.matchingRules(""));
          assertEquals(ids(0, 1), set.matchingRules("abc"));
        }
      }
      assertEquals(ids(2, 3, 4), set.matchingRules("\0\u007f\r"));
      assertEquals(ids(5), set.matchingRules("a".repeat(200) + "b"));
    }
  }

  @Test
  void batchMatchesIndependentCallsThroughGrowthAndUnequalTails() throws Exception {
    var patterns = List.of("a", "a$", "^a", "ab", "a{150}b$", "b", "\\ba\\b", "b");
    try (var batch = AsciiRuleSet.compile(patterns);
        var single = AsciiRuleSet.compile(patterns)) {
      String[] texts = {
        "a".repeat(151) + "b", "a".repeat(150) + "a", "b", "", "a", "ab", "b", "ab", "!a!"
      };
      assertEquals(0, batch.matchingRecords(new String[0]).length);
      for (int i = 0; i < 3; i++) {
        var hits = batch.matchingRecords(texts);
        assertEquals(texts.length, hits.length);
        for (int k = 0; k < texts.length; k++)
          assertEquals(single.matchingRules(texts[k]), hits[k]);
        hits[2].clear();
        assertEquals(ids(5, 7), hits[6]);
      }
      for (String[] bad :
          List.of(
              new String[] {"a", "b\n"},
              new String[] {"a\u0080", "b"},
              new String[] {"b", "", "\n"})) {
        assertThrows(IllegalArgumentException.class, () -> batch.matchingRecords(bad));
      }
      assertEquals(ids(0, 1, 2, 6), batch.matchingRecords(new String[] {"b", "a"})[1]);
    }
  }

  @Test
  void callerOwnedOutputIsReplacedAndClearedOnInvalidInput() throws Exception {
    var patterns = new java.util.ArrayList<>(java.util.Collections.nCopies(130, "x"));
    patterns.add("y$");
    var dst = ids(721);
    var set = AsciiRuleSet.compile(patterns);
    try (set) {
      for (String line : List.of("y", "xy", "", "x", "z", "y")) {
        set.matchingRulesInto(line, dst);
        assertEquals(set.matchingRules(line), dst);
      }
      assertThrows(IllegalArgumentException.class, () -> set.matchingRulesInto("x!\n", dst));
      assertTrue(dst.isEmpty());
      set.matchingRulesInto("y", dst);
      assertEquals(ids(130), dst);
    }
    assertThrows(IllegalStateException.class, () -> set.matchingRulesInto("x", dst));
  }
}
