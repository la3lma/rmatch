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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

final class SingleHistoryTest {
  // Expressions tested with PADDING cannot consume it. Leave the right edge at EOF.
  private static final String PADDING = ".".repeat(65_534) + "🐈";

  // Zero is unambiguous because a reported match must consume at least one UTF-16 unit.
  private static Action collect(Buffer input, int offset, int[] ends) {
    return (buffer, start, end) -> {
      assertSame(input, buffer);
      assertTrue(offset <= start && start < end && end <= offset + ends.length);
      int index = Math.toIntExact(start - offset);
      assertEquals(0, ends[index], "duplicate match at " + start);
      ends[index] = Math.toIntExact(end - offset);
    };
  }

  private static int[] scan(String pattern, String prefix, String text)
      throws RegexpParserException {
    Buffer input = RMatch.stringBuffer(prefix + text);
    int[] ends = new int[text.length()];
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(pattern, collect(input, prefix.length(), ends));
      matcher.match(input);
    }
    return ends;
  }

  @Test
  void retainsDifferentEarlierEndsUntilALaterAcceptance() throws RegexpParserException {
    assertArrayEquals(new int[] {1, 2, 3}, scan("a|a+b", PADDING, "aaa"));
    assertArrayEquals(new int[] {1, 2, 3, 0}, scan("a|a+b", PADDING, "aaa!"));
    assertArrayEquals(new int[] {4, 4, 4, 0}, scan("a|a+b", PADDING, "aaab"));
  }

  @Test
  void keepsUnmatchedAndMissingStartsDistinct() throws RegexpParserException {
    assertArrayEquals(new int[] {1, 0, 0}, scan("a|[ab]+z", PADDING, "abb"));
    assertArrayEquals(new int[] {4, 4, 4, 0}, scan("a|[ab]+z", PADDING, "abbz"));
    assertArrayEquals(new int[] {9, 0, 9, 0, 9, 9, 9, 0, 0}, scan("a[ab]+x", PADDING, "ababaaaax"));
    assertArrayEquals(new int[] {0, 3, 3, 0, 5}, scan("[ab]*", PADDING, "!ab!a"));
    assertArrayEquals(new int[513], scan("a+b", PADDING, "a".repeat(513)));
  }

  @Test
  void separatesLargeRunsWithDifferentOutcomes() throws RegexpParserException {
    String text = "a".repeat(513) + "b!" + "a".repeat(259);
    int[] expected = new int[text.length()];
    Arrays.fill(expected, 0, 513, 514);
    for (int i = 515; i < text.length(); i++) {
      expected[i] = i + 1;
    }
    assertArrayEquals(expected, scan("a|a+b", PADDING, text));
  }

  @Test
  void stopsAndCanRetryDuringBothDelimiterAndEofDelivery() throws RegexpParserException {
    for (String text : List.of("aaa!aaab", "aaa")) {
      Buffer input = RMatch.stringBuffer(PADDING + text);
      int[] first = new int[text.length()];
      int[] second = new int[text.length()];
      Action a = collect(input, PADDING.length(), first);
      Action b = collect(input, PADDING.length(), second);
      AtomicInteger calls = new AtomicInteger();
      IllegalStateException stop = new IllegalStateException("stop");
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        matcher.add("a|a+b", a);
        matcher.add("a|a+b", a);
        matcher.add(
            "a|a+b",
            (buffer, start, end) -> {
              if (calls.incrementAndGet() == 2) {
                throw stop;
              }
              b.performMatch(buffer, start, end);
            });
        assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
        assertEquals(2, calls.get());
        Arrays.fill(first, 0);
        Arrays.fill(second, 0);
        matcher.match(input);
        int[] expected = scan("a|a+b", "", text);
        assertArrayEquals(expected, first);
        assertArrayEquals(expected, second);
      }
    }
  }

  @Test
  void agreesWithShortInputsOnRandomOverlappingStarts() throws RegexpParserException {
    Random random = new Random(4282026L);
    String alphabet = "aaaaaaabbcxz!\n\0é中🐈";
    StringBuilder sample = new StringBuilder();
    for (int i = 0; i < 4096; i++) {
      sample.append(alphabet.charAt(random.nextInt(alphabet.length())));
    }
    String text = sample.append("aaaaabaaaa").toString();
    for (String pattern :
        List.of("a|a+b", "a|[ab]+z", "a[ab]+x", "[ab]*", "a+(bc)?", "[a-z]+", "[abé中]+x?")) {
      assertArrayEquals(scan(pattern, "", text), scan(pattern, PADDING, text), pattern);
    }
  }

  @Test
  void keepsCandidatesAtTheLastUnitAndAcrossPlanChanges() throws RegexpParserException {
    String rule = "[a-z][0-9]+|a";
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      List<String> seen = new java.util.ArrayList<>();
      matcher.add(rule, (b, start, end) -> seen.add(start + "-" + end));
      for (int size : new int[] {48, 65536, -65537, 65535, 65538}) {
        int n = Math.abs(size);
        String text = "b".repeat(n - 5) + "a!b7a";
        Buffer input =
            size < 0
                ? new Buffer() {
                  public boolean hasCharAt(long pos) {
                    return pos >= 0 && pos < text.length();
                  }

                  public char charAt(long pos) {
                    return text.charAt(Math.toIntExact(pos));
                  }
                }
                : RMatch.stringBuffer(text);
        seen.clear();
        matcher.match(input);
        var expected = List.of((n - 5) + "-" + (n - 4), (n - 3) + "-" + (n - 1), (n - 1) + "-" + n);
        assertEquals(expected.stream().sorted().toList(), seen.stream().sorted().toList());
      }
    }
  }

  @Test
  void preservesEachStartAcrossTheDotStarCutoff() throws RegexpParserException {
    // Bound the dense case so it also runs when the ordinary scanner is forced.
    for (int size : new int[] {1, 63, 64, 65, 100, 200, 1000}) {
      String text = "A".repeat(size);
      int[] ends = new int[size];
      Arrays.setAll(ends, i -> i + 1);
      assertArrayEquals(ends, scan(".*[^A-Z]|[A-Z]", "", text));

      // The last non-capital changes every earlier answer, even across a newline.
      String mixed = text + "\nB!AA";
      int[] extended = new int[mixed.length()];
      Arrays.fill(extended, 0, size + 3, size + 3);
      extended[size + 3] = size + 4;
      extended[size + 4] = size + 5;
      assertArrayEquals(extended, scan(".*[^A-Z]|[A-Z]", "", mixed));
    }
  }

  @Test
  void shortDotStarKeepsOverlappingSuffixesAndMisses() throws RegexpParserException {
    String text = "x".repeat(96);
    assertArrayEquals(new int[96], scan(".*end", "", text));
    int[] ends = new int[102];
    Arrays.fill(ends, 0, 100, 102);
    assertArrayEquals(ends, scan(".*end", "", text + "endend"));
    Arrays.fill(ends, 102);
    assertArrayEquals(ends, scan(".*", "", text + "endend"));
  }
}
