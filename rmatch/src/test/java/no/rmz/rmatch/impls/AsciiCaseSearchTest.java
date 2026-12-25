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
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.interfaces.NDFANode;
import no.rmz.rmatch.interfaces.Regexp;
import org.junit.jupiter.api.Test;

final class AsciiCaseSearchTest {
  private static final String PADDING = ".".repeat(65_536);

  private static List<String> variants(String lower) {
    List<String> words = new ArrayList<>();
    for (int bits = 0; bits < (1 << lower.length()); bits++) {
      char[] letters = lower.toCharArray();
      for (int j = 0; j < letters.length; j++) {
        if ((bits & (1 << j)) != 0) {
          letters[j] = Character.toUpperCase(letters[j]);
        }
      }
      words.add(new String(letters));
    }
    return words;
  }

  private static Map<String, Regexp> terms(String lower) {
    Map<String, Regexp> terms = new LinkedHashMap<>();
    NDFANode node = mock(NDFANode.class);
    for (String word : variants(lower)) {
      Regexp term = new RegexpImpl(word);
      term.setMyNDFANode(node);
      terms.put(word, term);
    }
    return terms;
  }

  @Test
  void requiresACompleteSetOfCompiledAsciiSpellings() {
    for (String word : List.of("aaaa", "sherl", "kitten")) {
      Map<String, Regexp> entries = terms(word);
      assertNotNull(AsciiCaseSearch.compile(entries));
      entries.remove(word);
      assertNull(AsciiCaseSearch.compile(entries));
      entries.put(word, new RegexpImpl(word));
      assertNull(AsciiCaseSearch.compile(entries));
    }
    Map<String, Regexp> mixed = terms("test");
    mixed.remove("test");
    mixed.put("rest", terms("rest").get("rest"));
    assertNull(AsciiCaseSearch.compile(mixed));
    for (String word : List.of("abc", "abcdefg", "café", "t.st", "a1bc")) {
      assertNull(AsciiCaseSearch.compile(terms(word)));
    }
  }

  @Test
  void dispatchesEverySpellingAndKeepsOriginalUtf16Offsets() throws RegexpParserException {
    for (String lower : List.of("note", "sherl", "kitten")) {
      List<String> words = variants(lower);
      List<Long> starts = new ArrayList<>();
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        for (String word : words) {
          matcher.add(
              word,
              (buffer, start, end) -> {
                assertEquals(word, buffer.getString(start, end));
                starts.add(start);
              });
        }
        String prefix = "🐈ſherl.Kitten.shērL.Ůote." + PADDING;
        for (String lead : List.of(prefix, prefix + ".")) {
          starts.clear();
          String text = lead + String.join(".", words);
          matcher.match(RMatch.stringBuffer(text));
          List<Long> expected = new ArrayList<>();
          for (String word : words) {
            expected.add((long) text.indexOf(word));
          }
          assertEquals(expected, starts.stream().sorted().toList());
        }
      }
    }
  }

  @Test
  void handlesBothStartsAndAnUnpairedTailAfterCallbackFailure() throws RegexpParserException {
    List<Long> starts = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (String word : variants("aaaa")) {
        matcher.add(
            word,
            (buffer, start, end) -> {
              assertEquals(word, buffer.getString(start, end));
              starts.add(start);
              if (start == 1) {
                throw stop;
              }
            });
      }
      assertSame(
          stop,
          assertThrows(
              IllegalStateException.class,
              () -> matcher.match(RMatch.stringBuffer("aAAaaA" + PADDING))));
      assertEquals(List.of(0L, 1L), starts);
      starts.clear();
      matcher.match(RMatch.stringBuffer(PADDING));
      assertEquals(List.of(), starts);
      matcher.match(RMatch.stringBuffer(PADDING + "aAAaaA"));
      assertEquals(List.of(65536L, 65537L, 65538L), starts);
    }
  }

  @Test
  void checksEveryGroupAlignmentAndTailAndRejectsLowBitAliases() throws RegexpParserException {
    final String pad = ".".repeat(262_144);
    for (String lower : List.of("aaaa", "sherl", "kitten")) {
      List<Long> starts = new ArrayList<>();
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        for (String word : variants(lower)) {
          matcher.add(
              word,
              (buffer, start, end) -> {
                assertEquals(word, buffer.getString(start, end));
                starts.add(start);
              });
        }
        StringBuilder alias = new StringBuilder();
        for (char c : lower.toCharArray()) {
          alias.append((char) (c + 256));
        }
        for (int offset = 0; offset < lower.length() - 1; offset++) {
          starts.clear();
          String prefix = alias + pad + ".".repeat(offset);
          String text = prefix + lower + "." + lower;
          matcher.match(RMatch.stringBuffer(text));
          starts.sort(Long::compareTo);
          assertEquals(
              List.of((long) prefix.length(), (long) text.length() - lower.length()), starts);
        }
        if (lower.equals("aaaa")) {
          starts.clear();
          matcher.match(RMatch.stringBuffer(pad + "aAAaaA"));
          starts.sort(Long::compareTo);
          assertEquals(List.of(262144L, 262145L, 262146L), starts);
        }
      }
    }
  }
}
