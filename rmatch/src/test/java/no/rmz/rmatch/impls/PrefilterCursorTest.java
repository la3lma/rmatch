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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.RMatch;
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
      final var input = new CountingBuffer(gap + "abc!" + gap + "abc1" + gap);
      matcher.match(input);
      assertEquals(List.of(260L), hits);
      // The generic buffer is read once to collect text and again to verify candidates.
      assertTrue(input.reads[128] > 1);
      assertTrue(input.reads[260] > 1);
      assertEquals(1, input.reads[64]);
      assertEquals(1, input.reads[192]);
      assertEquals(1, input.reads[320]);

      hits.clear();
      final var miss = new CountingBuffer(gap);
      matcher.match(miss);
      for (int reads : miss.reads) assertEquals(1, reads);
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

  private static final class CountingBuffer implements Buffer {
    private final String text;
    private final int[] reads;

    CountingBuffer(final String text) {
      this.text = text;
      reads = new int[text.length()];
    }

    @Override
    public boolean hasCharAt(final long pos) {
      return pos >= 0 && pos < text.length();
    }

    @Override
    public char charAt(final long pos) {
      final int index = Math.toIntExact(pos);
      reads[index]++;
      return text.charAt(index);
    }
  }
}
