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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

final class FirstAcceptanceTest {
  private static void enableWideAssertions(Matcher matcher) throws RegexpParserException {
    for (int i = 0; i < WideTransition.MIN_WIDTH; i++) {
      matcher.add("^unused" + i, (b, s, e) -> fail("unexpected filler match"));
    }
  }

  @Test
  void reportsEachStartAndEachRuleEvenIfSeveralFirstAcceptTogether() throws RegexpParserException {
    List<String> actual = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      enableWideAssertions(matcher);
      matcher.add("a[ac]*z", (b, s, e) -> actual.add("one@" + s + "-" + e));
      matcher.add("a[ac]+zx?", (b, s, e) -> actual.add("two@" + s + "-" + e));
      matcher.add("a[ac]+zy", (b, s, e) -> actual.add("later@" + s + "-" + e));
      matcher.add("a[ac]+z$", (b, s, e) -> actual.add("eof@" + s + "-" + e));
      // Gaps are not additional starts. A new acceptance can update only its own expression.
      assertSpans(
          matcher,
          actual,
          "acacaczx!",
          "one@0-7",
          "one@2-7",
          "one@4-7",
          "two@0-8",
          "two@2-8",
          "two@4-8");
      assertSpans(
          matcher,
          actual,
          "acacaczy",
          "one@0-7",
          "one@2-7",
          "one@4-7",
          "two@0-7",
          "two@2-7",
          "two@4-7",
          "later@0-8",
          "later@2-8",
          "later@4-8");
      assertSpans(
          matcher, actual, "éacacz", "one@1-6", "one@3-6", "two@1-6", "two@3-6", "eof@1-6",
          "eof@3-6");
      actual.clear();
      matcher.match(RMatch.stringBuffer("acacac"));
      assertTrue(actual.isEmpty(), "Pending starts alone must produce no EOF callbacks");
      assertSpans(matcher, actual, "az", "one@0-2");
    }
  }

  @Test
  void retainsDifferentEndsAndMissingAnswersAfterImmediateAcceptance()
      throws RegexpParserException {
    List<String> actual = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      enableWideAssertions(matcher);
      matcher.add("a|a+b", (b, s, e) -> actual.add("branch@" + s + "-" + e));
      matcher.add("a+", (b, s, e) -> actual.add("run@" + s + "-" + e));
      matcher.add("[ac]+z", (b, s, e) -> actual.add("late@" + s + "-" + e));
      assertSpans(
          matcher,
          actual,
          "aaa",
          "branch@0-1",
          "branch@1-2",
          "branch@2-3",
          "run@0-3",
          "run@1-3",
          "run@2-3");
      assertSpans(
          matcher,
          actual,
          "aaab!",
          "branch@0-4",
          "branch@1-4",
          "branch@2-4",
          "run@0-3",
          "run@1-3",
          "run@2-3");
      assertSpans(
          matcher, actual, "accz", "branch@0-1", "run@0-1", "late@0-4", "late@1-4", "late@2-4");
      actual.clear();
      matcher.match(RMatch.stringBuffer("acc"));
      assertEquals(List.of("branch@0-1", "run@0-1"), actual.stream().sorted().toList());
    }
  }

  private static void assertSpans(
      Matcher matcher, List<String> actual, String text, String... expected) {
    actual.clear();
    matcher.match(RMatch.stringBuffer(text));
    assertEquals(
        Arrays.stream(expected).sorted().toList(), actual.stream().sorted().toList(), text);
  }

  @Test
  void stopsAfterActionFailureAndCanRetryWithAForwardOnlyBuffer() throws RegexpParserException {
    List<String> spans = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    IllegalStateException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      enableWideAssertions(matcher);
      Buffer retry =
          new Buffer() {
            private final String text = "acacacz";
            private long furthest = -1;

            @Override
            public boolean hasCharAt(long pos) {
              assertTrue(pos >= furthest - 1);
              furthest = Math.max(pos, furthest);
              return pos >= 0 && pos < text.length();
            }

            @Override
            public char charAt(long pos) {
              assertTrue(hasCharAt(pos));
              return text.charAt(Math.toIntExact(pos));
            }
          };
      Action collect =
          (b, s, e) -> {
            if (calls.incrementAndGet() == 1) {
              throw stop;
            }
            assertSame(retry, b);
            spans.add(s + "-" + e);
          };
      matcher.add("a[ac]*z", collect);
      matcher.add("a[ac]*z", collect);
      matcher.add("a[ac]*z[ac]+x", (b, s, e) -> fail("unaccepted rule"));
      assertSame(
          stop,
          assertThrows(
              IllegalStateException.class,
              () -> matcher.match(RMatch.stringBuffer("acacaczacacacz"))));
      assertEquals(1, calls.get());
      matcher.match(retry);
      assertEquals(List.of("0-7", "2-7", "4-7"), spans.stream().sorted().toList());
    }
  }
}
