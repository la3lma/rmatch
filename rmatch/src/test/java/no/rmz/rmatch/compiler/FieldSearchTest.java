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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.impls.RegexpImpl;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;
import org.junit.jupiter.api.Test;

final class FieldSearchTest {
  private static final String PADDING = "~".repeat(70_000);
  private static final List<String> FIELDS =
      List.of(
          "[0-9]{2}:[0-9]{2}",
          "pid\\[\\d+\\]:",
          "A[BC]+D",
          "x[0-9]+[ \\r]",
          "a[ab]a",
          "col\\s+end",
          "[A-Z]{2}-[0-9a-fA-F]{3}",
          "[a-z]aba[0-9]");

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

  private static FieldSearch compile(List<String> fields) {
    Map<String, Regexp> rules = new HashMap<>();
    for (String field : fields) {
      rules.put(field, new RegexpImpl(field));
    }
    return FieldSearch.compile(rules);
  }

  @Test
  void unsupportedOrAmbiguousRuleRejectsTheWholeSet() {
    assertNull(compile(List.of()));
    assertNotNull(compile(FIELDS));
    for (String field :
        List.of(
            "word",
            "(?i)a\\d",
            "\\d+",
            "id\\d+",
            "\\d+id",
            "id\\d+0",
            "x1\\d+x",
            "x\\d+A\\d+z",
            "x\\d{1,2}",
            "x\\d*Z",
            "x\\d?Z",
            "(x)\\d",
            "x\\d|a",
            "x[^a]",
            "x.\\d",
            "^x\\d",
            "x\\d$",
            "\\bx\\d",
            "x\\d\\B",
            "x\\d{128}",
            "\\d[abc]",
            "x[z-a]",
            "x[é]")) {
      assertNull(compile(List.of("id\\d", field)), field);
    }
    List<String> many = new ArrayList<>();
    for (int i = 0; i < 16; i++) {
      many.add("id" + i + "\\d");
    }
    assertNotNull(compile(many));
    many.add("last\\d");
    assertNull(compile(many));
  }

  @Test
  void verifiesAllStartsIncludingOverlapsAndTruncatedRuns() throws RegexpParserException {
    String sample = "12:34:56 pid[123]: pid[2] ACBCCD x31\r x2  aaaa col\t\nend AB-a3C zababa1 ";
    String text = sample + PADDING + "🐈" + sample + "x" + "7".repeat(1_000) + " ";
    List<String> actual = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      for (String field : FIELDS) {
        Action action = (b, start, end) -> actual.add(field + "@" + start + "-" + end);
        matcher.add(field, action);
        matcher.add(field, action);
      }
      for (String s : List.of(text, text + "pid[65", sample, "")) {
        for (Buffer input : List.of(new GenericBuffer(s), new RegexStringBuffer(s))) {
          actual.clear();
          matcher.match(input);
          Collections.sort(actual);
          assertEquals(expected(s), actual);
        }
      }
    }
  }

  private static List<String> expected(String text) {
    List<String> result = new ArrayList<>();
    for (String field : FIELDS) {
      java.util.regex.Matcher m = Pattern.compile(field).matcher(text);
      for (boolean found = m.find(); found; found = m.find(m.start() + 1)) {
        result.add(field + "@" + m.start() + "-" + m.end());
      }
    }
    Collections.sort(result);
    return result;
  }

  @Test
  void abortAndRetryPreserveCallbacks() throws RegexpParserException {
    IllegalStateException stop = new IllegalStateException();
    List<String> output = new ArrayList<>();
    Buffer input = RMatch.stringBuffer("x1!x2!" + PADDING);
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          "x\\d+!",
          (b, start, end) -> {
            assertSame(input, b);
            output.add(b.getString(start, end));
            if (output.size() == 1) {
              throw stop;
            }
          });
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      assertEquals(1, output.size());
      matcher.match(input);
      assertEquals(3, output.size());
      assertEquals(List.of("x1!", "x2!"), output.subList(1, 3).stream().sorted().toList());
    }
  }
}
