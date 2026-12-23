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
package no.rmz.rmatch.impls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.compiler.NDFACompilerImpl;
import no.rmz.rmatch.interfaces.*;
import org.junit.jupiter.api.Test;

final class WideTransitionTest {
  @Test
  void unionMatchesIndividualClosuresAcrossAllContexts() throws Exception {
    final RegexpStorage storage =
        new RegexpStorageImpl(new NodeStorageImpl(), new NDFACompilerImpl());
    final List<NDFANode> roots = new ArrayList<>();
    for (final String rule :
        List.of("^a$", "\\ba\\B", "\\Ba\\b", "(?:^|-)a?", "(ab|b)*c", "a+", "^é", "a?\\b")) {
      storage.add(rule, (b, start, end) -> {});
      roots.add(storage.getRegexp(rule).getMyNode());
    }
    final WideTransition wide = new WideTransition(roots);
    for (int mask = 0; mask < 16; mask++) {
      final MatchContext context =
          new MatchContext((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, (mask & 8) != 0);
      for (final char ch : "a-bcé!".toCharArray()) {
        final TreeSet<NDFANode> expected = new TreeSet<>();
        for (final NDFANode root : roots) {
          expected.addAll(root.getNextSet(ch, context));
        }
        assertEquals(expected, wide.step(ch, context));
      }
    }
  }

  @Test
  void sharedPrefixesPreserveOverlapsActionsAndLineBoundaries() throws Exception {
    final List<String> expected = new ArrayList<>();
    final List<String> actual = new ArrayList<>();
    // Wrapping the compiler keeps the original per-node algorithm as an independent oracle.
    try (Matcher narrow =
            new MatcherImpl(new NDFACompilerImpl()::compile, RegexpFactory.DEFAULT_REGEXP_FACTORY);
        Matcher wide = new MatcherImpl()) {
      register(narrow, expected);
      register(wide, actual);
      for (final String text :
          List.of("a0 a1a2\na12", "aa3\na4\na5 ", "éa45 a123", " a3a3", "", "a0 a1a2\na12")) {
        assertEquals(scan(narrow, expected, text), scan(wide, actual, text), text);
        if (!text.isEmpty()) {
          assertFalse(actual.isEmpty());
        }
      }
    }
  }

  private static void register(final Matcher matcher, final List<String> hits) throws Exception {
    for (int i = 0; i < WideTransition.MIN_WIDTH + 1; i++) {
      final String rule = "(?:^|\\b|a|é)a" + i + "(?:$|\\b|a)";
      matcher.add(rule, (b, s, e) -> hits.add(rule + "@" + s + "-" + e));
    }
    matcher.add("a[0-9]+", (b, s, e) -> hits.add("first@" + s + "-" + e));
    matcher.add("a[0-9]+", (b, s, e) -> hits.add("second@" + s + "-" + e));
  }

  private static List<String> scan(
      final Matcher matcher, final List<String> hits, final String text) {
    hits.clear();
    matcher.match(RMatch.stringBuffer(text));
    Collections.sort(hits);
    return hits;
  }
}
