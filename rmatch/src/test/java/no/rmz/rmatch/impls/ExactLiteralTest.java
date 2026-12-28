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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.PatternFlag;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.interfaces.Regexp;
import org.junit.jupiter.api.Test;

final class ExactLiteralTest {
  private static final String PADDING = "~".repeat(70_000);
  private static final List<String> MIXED_WORDS =
      List.of(
          "aaaa", "aaaaaa", "Baaaab", "Caaaab", "Daaaab", "Eaaaab", "Faaaab", "Gaaaab", "Haaaab",
          "Iaaaab");
  private static final List<String> LOG_WORDS =
      List.of(
          "disk read",
          "read error",
          "disk read error",
          "queue full",
          "node restart",
          "cache miss",
          "disk sync",
          "block lost",
          "link reset",
          "user login");
  private Buffer input;

  private record GenericBuffer(String text) implements Buffer {
    @Override
    public boolean hasCharAt(long pos) {
      return pos >= 0 && pos < text.length();
    }

    @Override
    public char charAt(long pos) {
      return text.charAt(Math.toIntExact(pos));
    }
  }

  private static void addDictionary(Matcher matcher) throws RegexpParserException {
    for (int i = 0; i < 128; i++) {
      matcher.add("absent_" + i, (b, start, end) -> fail("Unexpected dictionary match"));
    }
  }

  @Test
  void reportsEveryOverlappingSpanAcrossBufferChanges() throws RegexpParserException {
    assertEquals(25, verifyOverlaps(true));
  }

  @Test
  void independentSearchAvoidsSetsWithHighlySharedInitials() {
    final var terms = new HashMap<String, Regexp>();
    for (String word :
        List.of(
            "Read block",
            "Write block",
            "Run",
            "ReAd",
            "READ",
            "Read",
            "ReAD",
            "Readers",
            "Readout")) {
      final Regexp term = mock(Regexp.class);
      when(term.getRexpString()).thenReturn(word);
      when(term.isCompiled()).thenReturn(true);
      terms.put(word, term);
      if (terms.size() == 2) {
        assertNotNull(SmallLiteralSearch.compile(terms));
      }
    }
    assertNull(SmallLiteralSearch.compile(terms));
  }

  @Test
  void smallSetReportsEveryOverlappingSpanAcrossBufferChanges() throws RegexpParserException {
    assertEquals(25, verifyOverlaps(false));
  }

  @Test
  void unicodeTermsUseUtf16OffsetsWithNoFoldingOrNormalization() throws RegexpParserException {
    final List<String> terms = List.of("🐈🐈", "🐈", "夏洛克·福尔摩斯", "é", "e\u0301", "Σ", "σ", "猫");
    final String text = "🐈🐈🐈Σ" + PADDING + "夏洛克·福尔摩斯e\u0301éσ猫🐈";
    final List<String> events = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (int i = 0; i < terms.size(); i++) {
        int id = i;
        matcher.add(terms.get(id), (b, s, e) -> events.add(id + "@" + s + "-" + e));
      }
      for (Buffer buffer : List.of(RMatch.stringBuffer(text), new GenericBuffer(text))) {
        events.clear();
        matcher.match(buffer);
        Collections.sort(events);
        assertEquals(expectedSpans(terms, text), events);
      }
    }
  }

  @Test
  void pairIndexChecksFullWordsIncludingCollisionsAndFinalPair() throws RegexpParserException {
    List<String> words =
        new ArrayList<>(List.of("ab", "abc", "Ab", "bc", "ba", "aba", "abab", "🐈", "🐈a", "猫猫"));
    for (char c = 'a'; c <= 'z'; c++) {
      words.add(c + "zz");
    }
    String text = "ababcAbzz" + PADDING + "🐈aBAbc猫猫猫aba";
    List<String> events = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (int i = 0; i < words.size(); i++) {
        int id = i;
        matcher.add(words.get(id), (b, s, e) -> events.add(id + "@" + s + "-" + e));
      }
      matcher.match(RMatch.stringBuffer(text));
    }
    Collections.sort(events);
    assertEquals(expectedSpans(words, text), events);
  }

  @Test
  void blockSearchRequiresEnoughWorkAndLeavesLargerSetsIndexed() {
    final var terms = new HashMap<String, Regexp>();
    for (int i = 0; i < 32; i++) {
      final String key = (char) ('a' + i % 10) + "xy" + i;
      final Regexp term = mock(Regexp.class);
      when(term.getRexpString()).thenReturn(key);
      when(term.isCompiled()).thenReturn(true);
      terms.put(key, term);
      if (terms.size() == 9 || terms.size() == 32) {
        assertNull(SmallLiteralSearch.compile(terms).blocks());
      } else if (terms.size() == 10 || terms.size() == 31) {
        assertNotNull(SmallLiteralSearch.compile(terms).blocks());
      }
    }
  }

  @Test
  void oneShortWordKeepsTheOriginalWorkThreshold() {
    Regexp[] terms = MIXED_WORDS.stream().map(RegexpImpl::new).toArray(Regexp[]::new);
    assertNull(BlockLiteralSearch.compile(java.util.Arrays.copyOf(terms, 9)));
    assertNotNull(BlockLiteralSearch.compile(terms));
  }

  @Test
  void mixedSearchCanChangeItsProbeChoiceBetweenInputs() throws RegexpParserException {
    // Both modes see an isolated short word. The frequent suffix cannot
    // contain the four-unit word, but its first unit aliases the same column.
    String frequent = "a~~~a".repeat(14000);
    String sparse = "~".repeat(70000);
    assertEquals(
        List.of(1, 1, 1, 1),
        checkLiteralSets(
            MIXED_WORDS,
            List.of(frequent + "~aaaa", sparse + "~aaaa", "aaaa~" + frequent, "aaaa~" + sparse)));
  }

  @Test
  void oneShortWordMatchesAtEveryFinalAlignment() throws RegexpParserException {
    // The last possible short start is either unprobed or already owned by the final group.
    assertEquals(
        List.of(1, 1, 1, 1, 1, 2, 2, 1, 4),
        checkLiteralSets(
            MIXED_WORDS,
            List.of(
                PADDING + "aaaa",
                PADDING + "~aaaa",
                PADDING + "~~aaaa",
                PADDING + "~~~aaaa",
                PADDING + "~~~~aaaa",
                PADDING + "aaaaa",
                PADDING + "Baaaab",
                PADDING + "Baaaa",
                "aaaaaa" + PADDING)));
  }

  @Test
  void shortWordAllowsEveryFollowingUnitAndVerifiesHashCollisions() throws RegexpParserException {
    StringBuilder text = new StringBuilder(PADDING);
    for (int i = 0; i < 64; i++) {
      text.append("~aaaa").append((char) (256 + i)).append("~~~~");
      text.append("~~~~").append((char) (256 + i)).append("aaaa~");
    }
    // The low six bits of š equal those of a. The same holds for Ģ and b.
    text.append("~aaaš~~~~~~ašaa~~~~~BaaaaĢ~~~~");
    assertEquals(List.of(129), checkLiteralSets(MIXED_WORDS, List.of(text.toString())));
  }

  @Test
  void mixedWordsDeliverEachDistinctActionInEveryUnrolledTail() throws RegexpParserException {
    // addWords registers each action twice. Only the short word has two distinct actions.
    List<String> words = new ArrayList<>(MIXED_WORDS);
    words.add("aaaa");
    // Vary the last pair across both positions in the loop and the scalar tail.
    assertEquals(
        List.of(3, 3, 3, 3),
        checkLiteralSets(
            words,
            List.of(
                PADDING + "Baaaab",
                PADDING + "~~~~~Baaaab",
                PADDING + "~~~~~~~~~~Baaaab",
                PADDING + "~~~~~~~~~~~~~~~Baaaab")));
  }

  @Test
  void mixedWordsCanRetryAfterTheSoleShortActionThrows() throws RegexpParserException {
    List<Long> starts = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (String word : MIXED_WORDS.subList(1, MIXED_WORDS.size())) {
        matcher.add(word, (b, start, end) -> fail("Unexpected long match"));
      }
      matcher.add(
          "aaaa",
          (b, start, end) -> {
            assertEquals(start + 4, end);
            starts.add(start);
            if (starts.size() == 1) {
              throw stop;
            }
          });
      // The hits use opposite wildcard endpoints, both inside the unrolled loop.
      Buffer buffer = RMatch.stringBuffer("~aaaa~~~~~aaaa" + PADDING);
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(buffer)));
      matcher.match(RMatch.stringBuffer(PADDING));
      assertEquals(1, starts.size());
      matcher.match(buffer);
      assertEquals(List.of(1L, 10L), starts.stream().skip(1).sorted().toList());
    }
  }

  @Test
  void repetitiveFinalBatchDeliversTheLastShortStartExactlyOnce() throws RegexpParserException {
    String sparse = "~".repeat(66_560);
    String dense = "a".repeat(1280);
    // A full batch owns 1280 starts. Check fallback in a partial last batch,
    // at its exact boundary and before a long suffix of overlapping matches.
    assertEquals(
        List.of(2552, 2554, 2556, 2558, 2560, 2562, 5112),
        checkLiteralSets(
            MIXED_WORDS,
            List.of(
                sparse + dense,
                sparse + dense + "a",
                sparse + dense + "aa",
                sparse + dense + "aaa",
                sparse + dense + "aaaa",
                sparse + dense + "aaaaa",
                sparse + dense + dense)));
  }

  @Test
  void blockSearchKeepsSingleAndMultipleCallbacksAcrossFallback() throws RegexpParserException {
    List<String> words = new ArrayList<>(LOG_WORDS);
    // addWords registers every action twice. Only read error has two distinct actions.
    words.add("read error");
    String line = "🐈 disk read error | queue full " + "~".repeat(100);
    // The shortest term gives stride eight. In the dense input every other probe hits
    // the shared "ad" bucket, triggering fallback before the final nested matches.
    String dense = "disk read error ".repeat(512) + PADDING + "disk read error";
    assertEquals(
        List.of(5 * 512 + 1, 4 * 513, 4),
        checkLiteralSets(
            words, List.of(line.repeat(512) + "link reset", dense, PADDING + "disk read error")));
  }

  @Test
  void blockSearchCanRetryWhenTwoTermsShareOneThrowingAction() throws RegexpParserException {
    List<String> hits = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop");
    Action action =
        (b, start, end) -> {
          hits.add(b.getString(start, end) + "@" + start + "-" + end);
          if (hits.size() == 1) {
            throw stop;
          }
        };
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (String word : LOG_WORDS.subList(2, LOG_WORDS.size())) {
        matcher.add(word, (b, start, end) -> fail("Unexpected log match"));
      }
      matcher.add("disk read", action);
      matcher.add("read error", action);
      Buffer text = RMatch.stringBuffer("🐈disk read|read error" + PADDING);
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(text)));
      assertEquals(1, hits.size());
      matcher.match(text);
      assertEquals(
          List.of("disk read@2-11", "read error@12-22"), hits.stream().skip(1).sorted().toList());
    }
  }

  @Test
  void sharedPairsPreserveNestedWordsOverlapsAndTheLastPossibleStart()
      throws RegexpParserException {
    // Several words share the same pair at the shortest length. Others differ in a single bit.
    List<String> words =
        List.of(
            "abca",
            "abcA",
            "abca_tail",
            "bcab",
            "cabc",
            "caBc",
            "ABca",
            "BcAB",
            "xxca",
            "zzca",
            "abca");
    String prefix = "abcabcabca_tail|abcA|ABca|xxca|zzca|BcAB|caBc|";
    StringBuilder text = new StringBuilder(prefix + PADDING);
    for (int i = 0; i < 64; i++) {
      int start = 512 + i * 257;
      text.replace(start, start + 9, "abca_tail");
    }
    // Both registrations of abca count, even when the longer tail is truncated.
    assertEquals(
        List.of(219, 211, 2, 0),
        checkLiteralSets(
            words,
            List.of(
                text + "abcabcabca",
                "ab\u0163a|abc\u0161|🐈" + text + "abca",
                PADDING + "abca_tai",
                PADDING + "abc")));
  }

  @Test
  void denseRunAfterSparsePrefixKeepsEveryStartAndCanRetryAfterAbort()
      throws RegexpParserException {
    List<String> words = new ArrayList<>(List.of("aaaaaaaaaa"));
    for (char c = 'a'; c <= 'i'; c++) {
      words.add(c + "aaaaaaaa");
    }
    String text = PADDING + "b" + "a".repeat(4096) + "!" + PADDING + "iaaaaaaaa";
    List<String> hits = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (int i = 0; i < words.size(); i++) {
        int id = i;
        matcher.add(
            words.get(id),
            (b, start, end) -> {
              hits.add(id + "@" + start + "-" + end);
              if (hits.size() == 17) {
                throw stop;
              }
            });
      }
      Buffer buffer = RMatch.stringBuffer(text);
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(buffer)));
      assertEquals(17, hits.size());
      matcher.match(RMatch.stringBuffer(PADDING));
      assertEquals(17, hits.size());
      matcher.match(buffer);
      assertEquals(expectedSpans(words, text), hits.stream().skip(17).sorted().toList());
    }
  }

  @Test
  void sharedSearchChecksLongerTailsAndTruncation() throws RegexpParserException {
    List<String> words = new ArrayList<>();
    for (char c = 'A'; c <= 'J'; c++) {
      words.add(c + "x".repeat(c - 'A') + " transfer");
    }
    StringBuilder text = new StringBuilder(PADDING);
    for (int i = 0; i < 90; i++) {
      String word = words.get(i % words.size());
      int start = 4096 + i * 101;
      text.replace(start, start + word.length(), word);
    }
    assertEquals(
        List.of(90, 1, 90),
        checkLiteralSets(
            words, List.of(text + "Jxxxxxxxxx transfe", PADDING + "A transfer", text.toString())));
  }

  private void addWords(Matcher matcher, List<String> words, List<String> actual)
      throws RegexpParserException {
    for (int i = 0; i < words.size(); i++) {
      int id = i;
      String word = words.get(i);
      Action action =
          (b, start, end) -> {
            assertSame(input, b);
            assertEquals(word, b.getString(start, end));
            actual.add(id + "@" + start + "-" + end);
          };
      matcher.add(word, action);
      matcher.add(word, action);
    }
  }

  private List<Integer> checkLiteralSets(List<String> words, List<String> texts)
      throws RegexpParserException {
    List<Integer> counts = new ArrayList<>();
    List<String> hits = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      addWords(matcher, words, hits);
      for (String text : texts) {
        input = RMatch.stringBuffer(text);
        hits.clear();
        matcher.match(input);
        Collections.sort(hits);
        assertEquals(expectedSpans(words, text), hits);
        counts.add(hits.size());
      }
    }
    return counts;
  }

  private int verifyOverlaps(boolean large) throws RegexpParserException {
    // Each list position has a distinct action, including the second registration for "aa".
    List<String> words =
        List.of("a", "aa", "aaa", "he", "she", "hers", "A_1", "aa", large ? "ers" : "hers A_1");
    List<String> actual = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      if (large) {
        addDictionary(matcher);
      }
      addWords(matcher, words, actual);
      String text = "aaaa" + PADDING + "é🐈ushers A_1aaa";
      for (Buffer buffer :
          List.of(RMatch.stringBuffer(text), new GenericBuffer(text), RMatch.stringBuffer(text))) {
        input = buffer;
        actual.clear();
        matcher.match(buffer);
        Collections.sort(actual);
        assertEquals(expectedSpans(words, text), actual);
      }
    }
    return actual.size();
  }

  @Test
  void throwingActionStopsDeliveryAndNextScanStartsFromTheRoot() throws RegexpParserException {
    assertEquals(List.of(0L, 0L, 1L), startsAfterRetry(true));
  }

  @Test
  void smallTermCanRetryAfterThrowingCallback() throws RegexpParserException {
    assertEquals(List.of(0L, 0L, 1L), startsAfterRetry(false));
  }

  private static List<Long> startsAfterRetry(boolean large) throws RegexpParserException {
    final List<Long> starts = new ArrayList<>();
    final IllegalStateException failure = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      if (large) {
        addDictionary(matcher);
      }
      matcher.add(
          "aa",
          (b, start, end) -> {
            starts.add(start);
            if (starts.size() == 1) {
              throw failure;
            }
          });
      Buffer text = RMatch.stringBuffer("aaa" + PADDING);
      assertSame(failure, assertThrows(IllegalStateException.class, () -> matcher.match(text)));
      assertEquals(List.of(0L), starts);
      matcher.match(text);
      return starts;
    }
  }

  private static List<String> expectedSpans(List<String> words, String text) {
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < words.size(); i++) {
      String word = words.get(i);
      for (int start = text.indexOf(word); start >= 0; start = text.indexOf(word, start + 1)) {
        expected.add(i + "@" + start + "-" + (start + word.length()));
      }
    }
    Collections.sort(expected);
    return expected;
  }

  @Test
  void oneResidualSharesTheOriginalBufferAndRetainsEveryStart() throws RegexpParserException {
    for (String residual : List.of("^aba", "aba[0-9]", "^aba[7]")) {
      final List<String> hits = new ArrayList<>();
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        addDictionary(matcher);
        Action literal =
            (b, s, e) -> {
              assertSame(input, b);
              hits.add("literal@" + s + "-" + e);
            };
        if (residual.equals("^aba[7]")) {
          // One single-character word also exercises the sparse dictionary.
          matcher.add("7", (b, s, e) -> hits.add("single@" + s));
        }
        matcher.add("aba", literal);
        matcher.add("aba", literal);
        matcher.add("aba", (b, s, e) -> hits.add("extra@" + s));
        matcher.add("ba", (b, s, e) -> hits.add("suffix@" + s));
        matcher.add(
            residual,
            (b, s, e) -> {
              assertSame(input, b);
              hits.add("residual@" + s + "-" + e);
            });
        for (int length : List.of(65536, 65535, 65537)) {
          String text = "aba7🐈ababa\n" + ".".repeat(length - 17) + "\naba7";
          int last = text.length() - 4;
          int width = residual.equals("^aba") ? 3 : 4;
          List<String> expected = new ArrayList<>();
          if (residual.equals("^aba[7]")) {
            expected.add("single@3");
            expected.add("single@" + (last + 3));
          }
          for (int start : List.of(0, 6, 8, last)) {
            expected.add("literal@" + start + "-" + (start + 3));
            expected.add("extra@" + start);
            expected.add("suffix@" + (start + 1));
          }
          expected.add("residual@0-" + width);
          expected.add("residual@" + last + "-" + (last + width));
          Collections.sort(expected);
          for (Buffer buffer : List.of(RMatch.stringBuffer(text), new GenericBuffer(text))) {
            hits.clear();
            input = buffer;
            matcher.match(buffer);
            assertEquals(expected, hits.stream().sorted().toList(), residual);
          }
        }
      }
    }
  }

  @Test
  void actionFailureInEitherPartAbortsTheScanAndAllowsRetry() throws RegexpParserException {
    for (String throwing : List.of("abc", "abc[0-9]")) {
      List<String> hits = new ArrayList<>();
      IllegalArgumentException failure = new IllegalArgumentException("stop");
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        addDictionary(matcher);
        for (String pattern : List.of("abc", "abc[0-9]")) {
          matcher.add(
              pattern,
              (b, s, e) -> {
                hits.add(pattern);
                if (pattern.equals(throwing) && Collections.frequency(hits, throwing) == 1) {
                  throw failure;
                }
              });
        }
        Buffer text = RMatch.stringBuffer("abc1" + PADDING + "abc2");
        assertSame(
            failure, assertThrows(IllegalArgumentException.class, () -> matcher.match(text)));
        assertEquals(throwing, hits.getLast());
        assertThrows(IllegalStateException.class, () -> matcher.add("late", (b, s, e) -> {}));
        int before = hits.size();
        matcher.match(text);
        assertEquals(
            List.of("abc", "abc", "abc[0-9]", "abc[0-9]"),
            hits.subList(before, hits.size()).stream().sorted().toList());
      }
    }
  }

  @Test
  void oneRegexOrFlaggedWordKeepsItsSemanticsInALiteralDictionary() throws RegexpParserException {
    for (boolean large : List.of(false, true)) {
      assertMixedDictionary(large, "c.t", Set.of(), "cut");
      assertMixedDictionary(large, "cat", Set.of(PatternFlag.CASE_INSENSITIVE), "CaT");
    }
  }

  private static void assertMixedDictionary(
      boolean large, String pattern, Set<PatternFlag> flags, String hit)
      throws RegexpParserException {
    List<String> found = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      if (large) {
        addDictionary(matcher);
      }
      Action collect = (b, start, end) -> found.add(b.getString(start, end));
      matcher.add("dog", collect);
      matcher.add(pattern, flags, collect);
      matcher.match(RMatch.stringBuffer("dog" + PADDING + hit));
    }
    Collections.sort(found);
    assertEquals(List.of(hit, "dog"), found);
  }
}
