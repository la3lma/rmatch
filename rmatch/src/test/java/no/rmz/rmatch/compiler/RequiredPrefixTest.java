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
package no.rmz.rmatch.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.impls.RegexpImpl;
import org.junit.jupiter.api.Test;

final class RequiredPrefixTest {
  private static String prefix(String source) throws RegexpParserException {
    RegexpImpl regexp = new RegexpImpl(source);
    regexp.setMyNDFANode(new NDFACompilerImpl().compile(regexp, null));
    return RequiredPrefix.find(regexp);
  }

  @Test
  void provesOnlyRequiredStepsOfTheCompiledPath() throws RegexpParserException {
    assertEquals("abc", prefix("abc(def|ghi)"));
    assertEquals("abc", prefix("abc\\d+"));
    assertEquals("abc", prefix("abc\\."));
    assertEquals("abc", prefix("abcd?"));
    assertEquals("夏洛克", prefix("夏洛克(·福尔摩斯|·福爾摩斯)?"));
    for (String source :
        List.of("abc|xyz", "abc?", "(?i)abc", "^abc", "abc$", "abc\\b", "[ab]cd", "ab.*")) {
      assertNull(prefix(source), source);
    }
  }

  private record Generic(String text) implements Buffer {
    public boolean hasCharAt(long pos) {
      return pos >= 0 && pos < text.length();
    }

    public char charAt(long pos) {
      return text.charAt(Math.toIntExact(pos));
    }
  }

  @Test
  void agreesWithGeneralScanForOverlapsAndPartialSuffixes() throws RegexpParserException {
    String text =
        "abcabcdabcaabccabcx012 abc. abc123 abcdef ababa abababa 🐈🐈🐈夏洛克·福尔摩斯"
            + "~".repeat(65536)
            + "夏洛克夏洛克·福 abcabcab";
    for (String pattern :
        List.of(
            "abc(abc)?",
            "abc(abc|ab|a)",
            "abc(def)?",
            "abc([a-z]+|[0-9]+)",
            "abc\\d+",
            "abc\\.",
            "abc[^0-9]*x",
            "abc.*z",
            "abc(abcd)?",
            "aba(ba)?",
            "🐈🐈?",
            "夏洛克(·福尔摩斯|·福爾摩斯)?",
            "abc|xyz")) {
      try (Matcher matcher = RMatch.newSingleMatcher()) {
        List<String> found = new ArrayList<>();
        matcher.add(pattern, (b, s, e) -> found.add(s + ":" + e));
        matcher.match(new Generic(text));
        Collections.sort(found);
        List<String> expected = List.copyOf(found);
        found.clear();
        matcher.match(RMatch.stringBuffer(text));
        Collections.sort(found);
        assertEquals(expected, found, pattern);
      }
    }
  }

  @Test
  void longestMatchAndOverlappingStartsSurviveAbortedScan() throws RegexpParserException {
    String padding = "~".repeat(65536);
    Buffer input = RMatch.stringBuffer("abababa" + padding + "abab");
    List<String> hits = new ArrayList<>();
    RuntimeException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          "aba(ba)?",
          (b, s, e) -> {
            assertSame(input, b);
            hits.add(s + ":" + e);
            if (hits.size() == 1) throw stop;
          });
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      assertEquals(1, hits.size());
      matcher.match(input);
      hits.remove(0);
      Collections.sort(hits);
      assertEquals(List.of("0:5", "2:7", "4:7", "65543:65546"), hits);
    }
  }
}
