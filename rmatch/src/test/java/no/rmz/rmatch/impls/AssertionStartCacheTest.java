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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import org.junit.jupiter.api.Test;

final class AssertionStartCacheTest {
  @Test
  void repeatedStartsDistinguishBothNeighborsAndLineEdgesAcrossScans() throws Exception {
    final Map<String, String> rules =
        Map.of(
            "start", "^a", "end", "a$", "word", "\\ba\\b", "inside", "\\Ba\\B", "prefix", "\\ba\\B",
            "suffix", "\\Ba\\b", "line", "^é$", "between", "\\bé\\b", "outside", "\\Bé\\B", "solo",
            "^x$");
    final List<String> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (final var rule : rules.entrySet()) {
        matcher.add(rule.getValue(), (b, s, e) -> hits.add(rule.getKey() + "@" + s + "-" + e));
      }
      // The middle 'a' has all four context bits clear, yet both non-boundaries hold.
      assertHits(
          matcher, hits, "aaa", "start@0-1", "prefix@0-1", "inside@1-2", "suffix@2-3", "end@2-3");
      assertHits(matcher, hits, " a ", "word@1-2");
      assertHits(matcher, hits, "\na\n", "start@1-2", "word@1-2", "end@1-2");
      // The word class is ASCII, so é separates the two words.
      assertHits(
          matcher, hits, "aéa", "start@0-1", "word@0-1", "between@1-2", "word@2-3", "end@2-3");
      assertHits(matcher, hits, "é", "line@0-1", "outside@0-1");
      hits.clear();
      matcher.match(RMatch.stringBuffer(""));
      assertEquals(List.of(), hits);
      assertHits(matcher, hits, "a", "start@0-1", "word@0-1", "end@0-1");
      assertHits(matcher, hits, "_a2", "inside@1-2");
      // A cached miss for x in the middle of a line must not suppress a later whole line.
      assertHits(matcher, hits, " x \nx\n x ", "solo@4-5");
      assertHits(matcher, hits, "x", "solo@0-1");
    }
  }

  private static void assertHits(
      final Matcher matcher, final List<String> hits, final String text, final String... expected) {
    hits.clear();
    matcher.match(RMatch.stringBuffer(text));
    assertEquals(Arrays.stream(expected).sorted().toList(), hits.stream().sorted().toList(), text);
  }
}
