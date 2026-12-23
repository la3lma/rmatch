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
import java.util.List;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.utils.RegexStringBuffer;
import org.junit.jupiter.api.Test;

final class TripleLiteralTest {
  private static final String BACKGROUND = "ax".repeat(32_768);

  private static List<Long> starts(String word, String text) throws RegexpParserException {
    Buffer input = RMatch.stringBuffer(text);
    List<Long> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          word,
          (buffer, start, end) -> {
            assertSame(input, buffer);
            assertEquals(word, buffer.getString(start, end));
            hits.add(start);
          });
      matcher.match(input);
    }
    return hits.stream().sorted().toList();
  }

  @Test
  void preservesOverlapsAtBothParitiesAcrossBlocksAndAtTheTail() throws RegexpParserException {
    StringBuilder text = new StringBuilder(BACKGROUND);
    List<Long> expected = new ArrayList<>();
    // A stride of 257 covers all offsets within the 48-start blocks.
    for (int i = 0; i < 128; i++) {
      int start = i * 257;
      text.replace(start, start + 5, "ababa");
      expected.add((long) start);
      expected.add(start + 2L);
    }
    expected.add((long) text.length());
    expected.add(text.length() + 2L);
    text.append("ababa");
    assertEquals(expected, starts("aba", text.toString()));
    text.setCharAt(2048, '\uFEFF');
    assertEquals(expected, starts("aba", text.toString()));
  }

  @Test
  void checksAllUtf16BitsAndRejectsPartialTails() throws RegexpParserException {
    String aliases = "\u8061bc|a\u8062c|ab\u8063|🐈";
    String prefix = aliases + "|" + aliases;
    String text = prefix + "abc" + BACKGROUND + "ab";
    assertEquals(List.of((long) prefix.length()), starts("abc", text));
  }

  @Test
  void identicalPairsReportBothStartsAfterAnAbortAndAChangedInput() throws RegexpParserException {
    StringBuilder text = new StringBuilder(BACKGROUND);
    text.setCharAt(0, '\uFEFF');
    text.replace(29, 36, "xaaaaax");
    Buffer input = RMatch.stringBuffer(text.toString());
    List<Long> hits = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          "aaa",
          (buffer, start, end) -> {
            hits.add(start);
            if (hits.size() == 2) {
              throw stop;
            }
          });
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      matcher.match(RMatch.stringBuffer(BACKGROUND));
      assertEquals(2, hits.size());
      matcher.match(input);
      assertEquals(List.of(30L, 31L, 32L), hits.stream().skip(2).sorted().toList());
    }
  }

  @Test
  void exercisesThePairScanOnEveryArchitecture() {
    final RegexpImpl term = new RegexpImpl("aaa");
    final List<Long> hits = new ArrayList<>();
    term.add(
        (buffer, start, end) -> {
          assertEquals("aaa", buffer.getString(start, end));
          hits.add(start);
        });
    final TripleSearch search = new TripleSearch(term);
    final StringBuilder text = new StringBuilder(BACKGROUND);
    text.setCharAt(0, '\uFEFF');
    // Hits starting on both sides of a block boundary, a dense run forcing
    // the fallback, then a final hit in the partial block.
    for (int start : List.of(46, 94, 142, 190, 238, 65_530)) {
      text.replace(start - 1, start + 6, "xaaaaax");
    }
    final String value = text.toString();
    final List<Long> expected = new ArrayList<>();
    for (int i = value.indexOf("aaa"); i >= 0; i = value.indexOf("aaa", i + 1)) {
      expected.add((long) i);
    }
    search.accept(new RegexStringBuffer(value));
    assertEquals(expected, hits);
    hits.clear();
    search.accept(new RegexStringBuffer(BACKGROUND));
    assertEquals(List.of(), hits);
  }
}
