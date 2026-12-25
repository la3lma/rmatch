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
import java.util.stream.LongStream;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

final class UnicodeLiteralTest {
  private static final String WORD = "夏洛夏";
  private static final String PADDING = "~".repeat(65_536);

  private static List<Long> starts(String word, String text) throws RegexpParserException {
    final Buffer input = RMatch.stringBuffer(text);
    final List<Long> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      Action action =
          (buffer, start, end) -> {
            assertSame(input, buffer);
            assertEquals(word, buffer.getString(start, end));
            hits.add(start);
          };
      matcher.add(word, action);
      matcher.add(word, action);
      matcher.match(input);
    }
    return hits.stream().sorted().toList();
  }

  @Test
  void preservesOverlapsAtBothEndsAcrossTheInputThreshold() throws RegexpParserException {
    for (int length : List.of(65_535, 65_536, 65_537)) {
      String text = WORD + "~".repeat(length - 8) + "夏洛夏洛夏";
      assertEquals(List.of(0L, length - 5L, length - 3L), starts(WORD, text));
    }
  }

  @Test
  void verifiesWholeWordAcrossWindowBoundaries() throws RegexpParserException {
    for (int offset : List.of(126, 127, 128, 255, 32767, 32768)) {
      String text = "~".repeat(offset) + "夏洛夏洛夏" + PADDING;
      assertEquals(List.of((long) offset, offset + 2L), starts(WORD, text));
    }
  }

  @Test
  void countsUtf16UnitsAndRejectsTruncatedTails() throws RegexpParserException {
    String text = "🐈🐈🐈" + PADDING + "🐈\uD83D";
    assertEquals(List.of(0L, 2L), starts("🐈🐈", text));
    // The low surrogate followed by the next high surrogate crosses a code point boundary.
    assertEquals(List.of(1L, 3L, PADDING.length() + 7L), starts("\uDC08\uD83D", text));
    assertEquals(List.of(), starts(WORD, PADDING + "夏洛"));
  }

  @Test
  void lateDenseCandidatesKeepTheTransitionHitAndDoNotAffectReuse() throws RegexpParserException {
    List<Long> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(WORD, (b, start, end) -> hits.add(start));
      for (int count : List.of(7, 8, 9, 15, 16, 17, 4096)) {
        String prefix = PADDING + "夏洛!".repeat(count);
        long at = prefix.length();
        matcher.match(RMatch.stringBuffer(prefix + "夏洛夏洛夏" + PADDING + WORD));
        assertEquals(
            List.of(at, at + 2, at + 5 + PADDING.length()), hits.stream().sorted().toList());
        hits.clear();
        matcher.match(RMatch.stringBuffer(PADDING));
        matcher.match(RMatch.stringBuffer(WORD + PADDING));
        assertEquals(List.of(0L), hits);
        hits.clear();
      }
    }
  }

  @Test
  void retryAfterAnAbortedDenseScanReportsEveryStart() throws RegexpParserException {
    Buffer input = RMatch.stringBuffer(PADDING + "夏洛".repeat(24) + "夏");
    IllegalStateException stop = new IllegalStateException("stop");
    List<Long> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          WORD,
          (b, start, end) -> {
            hits.add(start);
            if (hits.size() == 17) {
              throw stop;
            }
          });
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      assertEquals(17, hits.size());
      matcher.match(input);
      assertEquals(
          LongStream.range(0, 24).map(i -> PADDING.length() + 2 * i).boxed().toList(),
          hits.stream().skip(17).sorted().toList());
    }
  }

  @Test
  void retriesSparseHitsWithTheOriginalBufferAndExclusiveEnd() throws RegexpParserException {
    String prefix = "~".repeat(127) + WORD + PADDING;
    Buffer input = RMatch.stringBuffer(prefix + WORD);
    IllegalStateException stop = new IllegalStateException("stop");
    List<Long> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          WORD,
          (buffer, start, end) -> {
            assertSame(input, buffer);
            assertEquals(WORD, buffer.getString(start, end));
            hits.add(start);
            if (hits.size() == 1) {
              throw stop;
            }
          });
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      assertEquals(1, hits.size());
      matcher.match(input);
      assertEquals(List.of(127L, (long) prefix.length()), hits.stream().skip(1).sorted().toList());
    }
  }

  @Test
  void sparseHitsReachEveryDistinctActionOnce() throws RegexpParserException {
    List<String> values = new ArrayList<>();
    Action first = (buffer, start, end) -> values.add("first " + buffer.getString(start, end));
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(WORD, first);
      matcher.add(
          WORD, (buffer, start, end) -> values.add("second " + buffer.getString(start, end)));
      matcher.add(WORD, first);
      matcher.match(RMatch.stringBuffer(PADDING + WORD));
      assertEquals(List.of("first " + WORD, "second " + WORD), values.stream().sorted().toList());
    }
  }
}
