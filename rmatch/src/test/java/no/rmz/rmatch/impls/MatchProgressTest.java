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
import java.util.List;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import org.junit.jupiter.api.Test;

final class MatchProgressTest {
  @Test
  void overlappingStartsKeepTheirLastFinalEndAcrossProgressAndEof() throws Exception {
    final List<String> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add("a+(bc)?", (b, s, e) -> hits.add(s + "-" + e));
      // The first pair finishes on a separator. The second reaches EOF inside the suffix.
      matcher.match(RMatch.stringBuffer("aabc!aab"));
      assertEquals(List.of("0-4", "1-4", "5-7", "6-7"), hits.stream().sorted().toList());

      hits.clear();
      matcher.match(RMatch.stringBuffer("aab!aabc"));
      assertEquals(List.of("0-2", "1-2", "4-8", "5-8"), hits.stream().sorted().toList());
    }
  }

  @Test
  void shrinkingCandidateSetsKeepOverlappingWildcardMatchesAlive() throws Exception {
    final List<String> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (final String pattern : List.of("ab.z", "ab[^!]+z", "abxz", "abcy", "abxy", "abq")) {
        matcher.add(pattern, (b, s, e) -> hits.add(pattern + "@" + s + "-" + e));
      }
      // Several patterns die on x. The long match must continue across the second ab.
      matcher.match(RMatch.stringBuffer("!!abxabzz!!!abxz"));
    }
    assertEquals(
        List.of(
            "ab.z@12-16",
            "ab.z@5-9",
            "ab[^!]+z@12-16",
            "ab[^!]+z@2-9",
            "ab[^!]+z@5-9",
            "abxz@12-16"),
        hits.stream().sorted().toList());
  }

  @Test
  void removingTheLastActiveSetStillDeliversItsCallbackBeforeTheNextStart() throws Exception {
    final List<String> hits = new ArrayList<>();
    final String text = "~~ab~~~ac";
    final Buffer input =
        new Buffer() {
          @Override
          public boolean hasCharAt(final long pos) {
            return pos >= 0 && pos < text.length();
          }

          @Override
          public char charAt(final long pos) {
            if (pos == 7) {
              // The first separator killed the last active set and queued its match.
              assertEquals(List.of("2-4"), hits);
            }
            return text.charAt(Math.toIntExact(pos));
          }
        };
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add("a[bc]", (b, s, e) -> hits.add(s + "-" + e));
      matcher.match(input);
    }
    assertEquals(List.of("2-4", "7-9"), hits);
  }
}
