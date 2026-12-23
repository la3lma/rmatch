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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

final class KeywordIndexTest {
  private static final int LIMIT = 64 * 1024;

  private static List<String> keywords(int count) {
    // "mo", "Mo", "//" and "m\u046f" collide. Also check that longer words
    // sharing a pair are verified through the end, including high UTF-16 bits.
    List<String> words =
        new ArrayList<>(
            List.of(
                "mo",
                "mO",
                "\u046do",
                "Mo",
                "\u016do",
                "m\u046f",
                "mod",
                "Mod",
                "mo\u0464",
                "mov",
                "move",
                "move_",
                "bo",
                "box",
                "bool",
                "oo",
                "ooo",
                "🐈",
                "🐈x",
                "x🐈"));
    // Keep enough distinct initials to select the literal search even at its upper bound.
    while (words.size() < count) {
      int i = words.size();
      words.add((char) ('a' + i % 26) + "_pad" + i);
    }
    return words;
  }

  @Test
  void comparesEveryUnitAcrossTermAndBufferThresholds() throws RegexpParserException {
    String prefix =
        "mO|\u046do|m\u026f|//d| /x|Mod|mod|mo\u0464|\u016dod|m\u046fd|move_|moveX|box|boooo|🐈x🐈|🐉x|";
    for (int count : List.of(31, 32, 33, 96)) {
      List<String> words = keywords(count);
      List<String> actual = new ArrayList<>();
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        for (String word : words) {
          matcher.add(word, (b, s, e) -> actual.add(word + "@" + s + "-" + e));
        }
        // Alternate Latin-1 and UTF-16 buffers. A final pair must not read a third unit.
        String body = prefix + "~".repeat(LIMIT - prefix.length() - 2);
        for (String text :
            List.of(
                body + "mo",
                "~".repeat(LIMIT - 4) + "mod",
                body + "🐈x",
                body + "//",
                "~".repeat(LIMIT - 2) + "bo",
                body + "🐈")) {
          actual.clear();
          matcher.match(RMatch.stringBuffer(text));
          List<String> expected = new ArrayList<>();
          for (String word : words) {
            for (int i = text.indexOf(word); i >= 0; i = text.indexOf(word, i + 1)) {
              expected.add(word + "@" + i + "-" + (i + word.length()));
            }
          }
          Collections.sort(expected);
          Collections.sort(actual);
          assertEquals(expected, actual, "terms=" + count + ", units=" + text.length());
        }
      }
    }
  }

  @Test
  void abortInsideSharedBucketDoesNotAffectTheNextBufferOrRetry() throws RegexpParserException {
    List<Long> first = new ArrayList<>();
    List<Long> second = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop inside keyword bucket");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (String word : keywords(32)) {
        if (!word.equals("mo")) {
          matcher.add(word, (b, s, e) -> assertEquals(word, b.getString(s, e)));
        }
      }
      Action collect = (b, s, e) -> first.add(s);
      matcher.add("mo", collect);
      matcher.add("mo", collect);
      matcher.add(
          "mo",
          (b, s, e) -> {
            second.add(s);
            if (second.size() == 1) {
              throw stop;
            }
          });
      Buffer input = RMatch.stringBuffer("mod|Mo|move" + "~".repeat(LIMIT) + "mo");
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      assertEquals(1, second.size());
      first.clear();
      matcher.match(RMatch.stringBuffer("//d|Mo|m\u046f|\u016do" + "~".repeat(LIMIT)));
      assertEquals(List.of(), first);
      assertEquals(1, second.size());
      matcher.match(input);
      List<Long> expected = List.of(0L, 7L, LIMIT + 11L);
      assertEquals(expected, first.stream().sorted().toList());
      assertEquals(expected, second.stream().skip(1).sorted().toList());
    }
  }
}
