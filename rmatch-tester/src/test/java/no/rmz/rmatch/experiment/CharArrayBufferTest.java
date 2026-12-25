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
package no.rmz.rmatch.experiment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.PatternFlag;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import org.junit.jupiter.api.Test;

final class CharArrayBufferTest {
  @Test
  void exposesOnlyTheRequestedUtf16Slice() {
    char[] source = "xx🐈猫yy".toCharArray();
    Buffer input = ArrayBuffers.wrap(source, 2, 3);
    assertEquals("🐈", input.getString(0, 2));
    assertEquals('猫', input.charAt(2));
    assertEquals("", input.getString(3, 3));
    assertFalse(input.hasCharAt(-1));
    assertFalse(input.hasCharAt(3));
    assertFalse(input.hasCharAt(1L << 32));
    assertFalse(ArrayBuffers.wrap(source, source.length, 0).hasCharAt(0));
    assertThrows(IndexOutOfBoundsException.class, () -> input.charAt(-1));
    assertThrows(IndexOutOfBoundsException.class, () -> input.charAt(3));
    assertThrows(IndexOutOfBoundsException.class, () -> input.getString(2, 4));
    assertThrows(IndexOutOfBoundsException.class, () -> input.getString(2, 1));
    assertThrows(IndexOutOfBoundsException.class, () -> ArrayBuffers.wrap(source, -1, 1));
    assertThrows(IndexOutOfBoundsException.class, () -> ArrayBuffers.wrap(source, 1, -1));
    assertThrows(
        IndexOutOfBoundsException.class, () -> ArrayBuffers.wrap(source, 2, Integer.MAX_VALUE));
  }

  @Test
  void overlappingStartsSurviveAnAbortAndTheViewSeesLaterWrites() throws RegexpParserException {
    int length = 65_539;
    int offset = 7;
    char[] source = new char[offset + length + 3];
    Arrays.fill(source, '~');
    "aa".getChars(0, 2, source, offset - 2);
    "aaaaa".getChars(0, 5, source, offset);
    "aaaaa".getChars(0, 5, source, offset + 63);
    "aaaaa".getChars(0, 5, source, offset + length - 3);
    Buffer input = ArrayBuffers.wrap(source, offset, length);
    List<Long> starts = new ArrayList<>();
    IllegalStateException stop = new IllegalStateException("stop");
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add(
          "aaa",
          (buffer, start, end) -> {
            assertSame(input, buffer);
            assertEquals("aaa", buffer.getString(start, end));
            starts.add(start);
            if (starts.size() == 2) throw stop;
          });
      assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(input)));
      assertEquals(2, starts.size());
      matcher.match(input);
      assertEquals(
          List.of(0L, 1L, 2L, 63L, 64L, 65L, 65_536L), starts.stream().skip(2).sorted().toList());
      Arrays.fill(source, offset, offset + length, '~');
      "aaa".getChars(0, 3, source, offset + 15);
      starts.clear();
      matcher.match(input);
      assertEquals(List.of(15L), starts);
    }
  }

  @Test
  void checksBothMaskHalvesAndAllScalarTails() throws RegexpParserException {
    List<Long> starts = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add("aba", (buffer, start, end) -> starts.add(start));
      for (int tail = 0; tail < 64; tail++) {
        int length = 8192 + tail;
        int base = tail + 1;
        char[] source = new char[base + length];
        for (int lane = 0; lane < 64; lane++) {
          int pos = base + lane * 65;
          "ababa".getChars(0, 5, source, pos);
          source[pos + 1] |= (lane & 1) << 15;
        }
        "aba".getChars(0, 3, source, base + length - 3);
        String expected = new String(source, base, length);
        List<Long> reference = new ArrayList<>();
        for (int i = expected.indexOf("aba"); i >= 0; i = expected.indexOf("aba", i + 1)) {
          reference.add((long) i);
        }
        starts.clear();
        matcher.match(ArrayBuffers.wrap(source, base, length));
        assertEquals(reference, starts.stream().sorted().toList());
      }
    }
  }

  @Test
  void honorsFlagsAndRegexSyntax() throws RegexpParserException {
    Buffer input = ArrayBuffers.wrap("abcaXc AbCabc".toCharArray(), 3, 7);
    List<String> found = new ArrayList<>();
    try (Matcher matcher = RMatch.newSingleMatcher()) {
      matcher.add("a.c", (b, s, e) -> found.add(b.getString(s, e)));
      matcher.add(
          "abc", Set.of(PatternFlag.CASE_INSENSITIVE), (b, s, e) -> found.add(b.getString(s, e)));
      matcher.match(input);
      assertEquals(List.of("AbC", "aXc"), found.stream().sorted().toList());
    }
  }
}
