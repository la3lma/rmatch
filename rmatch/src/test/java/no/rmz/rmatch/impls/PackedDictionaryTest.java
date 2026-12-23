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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;
import org.junit.jupiter.api.Test;

final class PackedDictionaryTest {
  @Test
  void fallsBackOnUnsupportedAlphabetsAndOversizePlans() {
    for (String word : List.of("a", "", "a b", "øY", "ab!", "aa中")) {
      assertNull(PackedDictionary.build(Map.of(1, new RegexpImpl(word)), false));
      assertNull(PackedDictionary.build(Map.of(1, new RegexpImpl(word)), true));
    }
    assertNull(PackedDictionary.build(Map.of(1, new RegexpImpl("a".repeat(8192))), false));
    assertNotNull(PackedDictionary.build(Map.of(1, new RegexpImpl("a".repeat(8191))), false));
  }

  @Test
  void highestStateCanCarryAHitWithoutWrapping() {
    String word = "a".repeat(32767);
    RegexpImpl term = new RegexpImpl(word);
    List<Long> starts = new ArrayList<>();
    term.add((buf, from, to) -> starts.add(from));
    PackedDictionary plan = PackedDictionary.build(Map.of(1, term), true);
    assertNotNull(plan);
    plan.scan(new RegexStringBuffer(word + "a"));
    assertEquals(List.of(0L, 1L), starts);
    assertNull(PackedDictionary.build(Map.of(1, new RegexpImpl(word + "a")), true));
  }

  @Test
  void boundsTotalWorkEvenWhenPrefixesAreShared() {
    String prefix = "a".repeat(16383);
    Map<Integer, Regexp> words = new HashMap<>();
    for (int i = 0; i < 16; i++) {
      words.put(i, new RegexpImpl(prefix + (char) ('A' + i)));
    }
    assertNotNull(PackedDictionary.build(words, true));
    words.put(16, new RegexpImpl("bb"));
    assertNull(PackedDictionary.build(words, true));
  }

  @Test
  void handlesCollidingPairsAndResetsAfterCallbackFailure() {
    for (boolean large : List.of(false, true)) {
      RegexpImpl term = new RegexpImpl("aa");
      List<Long> starts = new ArrayList<>();
      term.add(
          (buf, from, to) -> {
            assertEquals("aa", buf.getString(from, to));
            starts.add(from);
            if (starts.size() == 1) throw new IllegalStateException("stop");
          });
      PackedDictionary plan = PackedDictionary.build(Map.of(1, term), large);
      // U+00E1 shares its low six bits with 'a'. The pair filter may accept it.
      RegexStringBuffer text = new RegexStringBuffer("áá🐈aaa");
      assertThrows(IllegalStateException.class, () -> plan.scan(text));
      plan.scan(new RegexStringBuffer("a"));
      plan.scan(text);
      assertEquals(List.of(4L, 4L, 5L), starts);
    }
  }

  @Test
  void preservesActionsAndSuffixesAcrossLongAndShortScans() throws RegexpParserException {
    for (int count : List.of(128, 5000)) {
      List<String> hits = new ArrayList<>();
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        for (int i = 0; i < count; i++) {
          matcher.add("Prefix_" + i, (b, s, e) -> hits.add("unexpected"));
        }
        for (String word : List.of("aba", "ba", "ababa")) {
          matcher.add(word, (b, s, e) -> hits.add(b.getString(s, e) + "@" + s));
        }
        Action extra = (b, s, e) -> hits.add("extra@" + s);
        matcher.add("aba", extra);
        matcher.add("aba", extra);
        for (int offset : List.of(65536, 0, 65537)) {
          hits.clear();
          matcher.match(RMatch.stringBuffer(".".repeat(offset) + "ababa"));
          assertEquals(
              List.of(
                  "aba@" + offset,
                  "aba@" + (offset + 2),
                  "ababa@" + offset,
                  "ba@" + (offset + 1),
                  "ba@" + (offset + 3),
                  "extra@" + offset,
                  "extra@" + (offset + 2)),
              hits.stream().sorted().toList());
        }
      }
    }
  }
}
