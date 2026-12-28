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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.utils.RegexStringBuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Isolated
final class PrefilterCursorTest {
  private String engine;
  private String prefilter;
  private String threshold;

  @BeforeEach
  void enableGeneralPrefilterForSmallFixtures() {
    engine = System.setProperty("rmatch.engine", "fastpath");
    prefilter = System.setProperty("rmatch.prefilter", "aho");
    threshold = System.setProperty("rmatch.prefilter.threshold", "1");
  }

  @AfterEach
  void restoreProperties() {
    restore("rmatch.engine", engine);
    restore("rmatch.prefilter", prefilter);
    restore("rmatch.prefilter.threshold", threshold);
  }

  private static void restore(final String key, final String old) {
    if (old == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, old);
    }
  }

  @Test
  void onlyThePrefilterReadsIdleGapsAndMisses() throws Exception {
    final var hits = new ArrayList<Long>();
    final String gap = ".".repeat(128);
    try (var matcher = RMatch.newSingleMatcher()) {
      matcher.add("abc[0-9]", (b, s, e) -> hits.add(s));
      final var input = spy(new RegexStringBuffer(gap + "abc!" + gap + "abc1" + gap));
      matcher.match(input);
      assertEquals(List.of(260L), hits);
      // The prefilter reads the backing string. The verifier skips the idle gaps.
      verify(input).charAt(128L);
      verify(input).charAt(260L);
      verify(input, never()).charAt(64L);
      verify(input, never()).charAt(192L);
      verify(input, never()).charAt(320L);

      hits.clear();
      final var miss = spy(new RegexStringBuffer(gap));
      matcher.match(miss);
      verify(miss, never()).charAt(anyLong());
      matcher.match(RMatch.stringBuffer(""));
      assertTrue(hits.isEmpty());
      matcher.match(RMatch.stringBuffer("abc9"));
      assertEquals(List.of(0L), hits);
    }
  }

  @Test
  void sharedAndOverlappingStartsRemainLivePastTheLastCandidate() throws Exception {
    final var hits = new ArrayList<String>();
    try (var matcher = RMatch.newSingleMatcher()) {
      matcher.add("abc[0-9][0-9]", (b, s, e) -> hits.add("long@" + s + "-" + e));
      matcher.add("abc[0-9]", (b, s, e) -> hits.add("short@" + s + "-" + e));
      matcher.add("bc[0-9]", (b, s, e) -> hits.add("inner@" + s + "-" + e));
      // The skipped supplementary character occupies two UTF-16 positions.
      matcher.match(RMatch.stringBuffer("abc12\uD83D\uDE00abc34"));
      assertEquals(
          List.of("inner@1-4", "inner@8-11", "long@0-5", "long@7-12", "short@0-4", "short@7-11"),
          hits.stream().sorted().toList());
    }
  }

  @Test
  void assertionFallbackRetainsLineAndWordContext() throws Exception {
    final var hits = new ArrayList<String>();
    try (var matcher = RMatch.newSingleMatcher()) {
      matcher.add("^abc[0-9]$", (b, s, e) -> hits.add("line@" + s + "-" + e));
      matcher.add("\\babc[0-9]\\b", (b, s, e) -> hits.add("word@" + s + "-" + e));
      matcher.match(RMatch.stringBuffer("xabc1\nabc2\n abc3"));
      assertEquals(
          List.of("line@6-10", "word@12-16", "word@6-10"), hits.stream().sorted().toList());
    }
  }

  @Test
  void boundedReadersDoNotRewindBetweenStringScans() throws Exception {
    for (String mode : List.of("fastpath", "legacy")) {
      System.setProperty("rmatch.engine", mode);
      final var seen = new ArrayList<Buffer>();
      final var spans = new ArrayList<String>();
      try (var matcher = RMatch.newSingleMatcher()) {
        matcher.add(
            "abc[0-9]",
            (b, s, e) -> {
              seen.add(b);
              spans.add(s + "-" + e);
            });
        matcher.match(new Window("abc0" + ".".repeat(20)));
        matcher.match(RMatch.stringBuffer("abc9"));
        final var reader = new Window("abc1" + ".".repeat(256) + "abc!" + "abc2");
        matcher.match(reader);
        matcher.match(new Window("..."));
        matcher.match(RMatch.stringBuffer("abc3"));
        assertEquals(List.of("0-4", "0-4", "0-4", "264-268", "0-4"), spans, mode);
        assertSame(reader, seen.get(2));
        assertSame(reader, seen.get(3));
      }
    }
  }

  @Test
  void readerBlocksPreserveCrossingAndFinalCandidates() throws Exception {
    for (String mode : List.of("fastpath", "legacy")) {
      System.setProperty("rmatch.engine", mode);
      final var hits = new ArrayList<Long>();
      try (var matcher = RMatch.newSingleMatcher()) {
        matcher.add("abc[0-9]", (b, s, e) -> hits.add(s));
        matcher.match(new Window(""));
        matcher.match(new Window(".".repeat(1020) + "abc1"));
        matcher.match(new Window("\u4e2d".repeat(1022) + "abc2" + ".".repeat(1022)));
        assertEquals(List.of(1020L, 1022L), hits, mode);
      }
    }
  }

  private static final class Window implements Buffer {
    private final String text;
    private long furthest = -1;

    Window(final String text) {
      this.text = text;
    }

    @Override
    public boolean hasCharAt(final long pos) {
      assertTrue(pos >= furthest - 1, () -> "Rewind from " + furthest + " to " + pos);
      furthest = Math.max(pos, furthest);
      return pos >= 0 && pos < text.length();
    }

    @Override
    public char charAt(final long pos) {
      assertTrue(hasCharAt(pos));
      return text.charAt(Math.toIntExact(pos));
    }
  }
}
