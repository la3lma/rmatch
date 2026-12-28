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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.compiler.NDFACompilerImpl;
import no.rmz.rmatch.interfaces.NodeStorage;
import no.rmz.rmatch.interfaces.Regexp;
import org.junit.jupiter.api.Test;

final class FastPathMatchEnginePrefilterThresholdTest {

  @Test
  void doesNotActivatePrefilterBelowThreshold() throws Exception {
    final String oldPrefilter = System.getProperty("rmatch.prefilter");
    try {
      System.setProperty("rmatch.prefilter", "aho");

      final FastPathMatchEngine engine = new FastPathMatchEngine(mock(NodeStorage.class));
      engine.configurePrefilter(patterns(4999), flags(4999), regexpMappings(4999));

      assertFalse(engine.hasConfiguredPrefilterForTesting());
    } finally {
      restoreSystemProperty("rmatch.prefilter", oldPrefilter);
    }
  }

  @Test
  void activatesPrefilterAtThreshold() throws Exception {
    final String oldPrefilter = System.getProperty("rmatch.prefilter");
    try {
      System.setProperty("rmatch.prefilter", "aho");

      final FastPathMatchEngine engine = new FastPathMatchEngine(mock(NodeStorage.class));
      engine.configurePrefilter(patterns(5000), flags(5000), regexpMappings(5000));

      assertTrue(engine.hasConfiguredPrefilterForTesting());
    } finally {
      restoreSystemProperty("rmatch.prefilter", oldPrefilter);
    }
  }

  @Test
  void dictionaryIndexIsLazyAndRespectsExplicitLimitsAndReconfiguration() {
    final String oldThreshold = System.getProperty("rmatch.prefilter.threshold");
    final String oldPrefilter = System.getProperty("rmatch.prefilter");
    try {
      System.setProperty("rmatch.prefilter", "aho");
      System.clearProperty("rmatch.prefilter.threshold");
      final var words = patterns(128);
      final var mappings = regexpMappings(128);
      mappings.forEach((word, regexp) -> when(regexp.getRexpString()).thenReturn(word));
      final var engine = new FastPathMatchEngine(new NodeStorageImpl());
      final var word = "literalPattern7";
      final var input = RMatch.stringBuffer(word + "~".repeat(65536));
      final var target = mappings.get(word);
      engine.configurePrefilter(words, flags(128), mappings);
      engine.match(RMatch.stringBuffer(word));
      verifyNoInteractions(target);
      engine.match(input);
      verify(target).performActions(input, 0, word.length() - 1);

      System.setProperty("rmatch.prefilter.threshold", "99999");
      engine.configurePrefilter(words, flags(128), mappings);
      engine.match(input);
      System.clearProperty("rmatch.prefilter.threshold");
      System.setProperty("rmatch.prefilter", "off");
      final var disabled = new FastPathMatchEngine(new NodeStorageImpl());
      disabled.configurePrefilter(words, flags(128), mappings);
      disabled.match(input);
      // Exactly one dispatch across all four scans.
      verify(target).performActions(input, 0, word.length() - 1);
    } finally {
      restoreSystemProperty("rmatch.prefilter.threshold", oldThreshold);
      restoreSystemProperty("rmatch.prefilter", oldPrefilter);
    }
  }

  @Test
  void mixedPlanRequiresLongStringsAndDefaultSettings() throws RegexpParserException {
    final String oldThreshold = System.getProperty("rmatch.prefilter.threshold");
    final String oldPrefilter = System.getProperty("rmatch.prefilter");
    try {
      System.setProperty("rmatch.prefilter", "aho");
      System.clearProperty("rmatch.prefilter.threshold");
      final var terms = patterns(127);
      terms.put(127, "abc");
      terms.put(128, "abc[0-9]");
      final var expressions = new RegexpStorageImpl(new NodeStorageImpl(), new NDFACompilerImpl());
      final Map<String, Regexp> mappings = new HashMap<>();
      final var hits = new AtomicInteger();
      for (String term : terms.values()) {
        expressions.add(term, (b, s, e) -> hits.incrementAndGet());
        mappings.put(term, expressions.getRegexp(term));
      }
      // Distinguish a split scan from a silent fallback to the full union.
      final var union = mock(NodeStorage.class);
      when(union.getNextFromStartNode('a')).thenThrow(new IllegalStateException("used union"));
      final var input = RMatch.stringBuffer("abc7" + ".".repeat(65532));
      final var engine = new FastPathMatchEngine(union);
      engine.configurePrefilter(terms, flags(129), mappings);
      engine.match(input);
      assertEquals(2, hits.get());
      assertThrows(IllegalStateException.class, () -> engine.match(RMatch.stringBuffer("abc7")));

      final var custom = new FastPathMatchEngine(union, false);
      custom.configurePrefilter(terms, flags(129), mappings);
      assertThrows(IllegalStateException.class, () -> custom.match(input));
      System.setProperty("rmatch.prefilter.threshold", "99999");
      engine.configurePrefilter(terms, flags(129), mappings);
      assertThrows(IllegalStateException.class, () -> engine.match(input));
      System.clearProperty("rmatch.prefilter.threshold");
      System.setProperty("rmatch.prefilter", "off");
      final var disabled = new FastPathMatchEngine(union);
      disabled.configurePrefilter(terms, flags(129), mappings);
      assertThrows(IllegalStateException.class, () -> disabled.match(input));
      assertEquals(2, hits.get());
    } finally {
      restoreSystemProperty("rmatch.prefilter.threshold", oldThreshold);
      restoreSystemProperty("rmatch.prefilter", oldPrefilter);
    }
  }

  @Test
  void releasesGeneralScanCandidatesOnSuccessAndFailure() {
    final String oldThreshold = System.getProperty("rmatch.prefilter.threshold");
    final String oldPrefilter = System.getProperty("rmatch.prefilter");
    try {
      System.setProperty("rmatch.prefilter", "aho");
      System.setProperty("rmatch.prefilter.threshold", "128");
      final var storage = mock(NodeStorage.class);
      final var engine = new FastPathMatchEngine(storage);
      engine.configurePrefilter(patterns(128), flags(128), regexpMappings(128));
      final var input = RMatch.stringBuffer("literalPattern7");
      // Observe the general path while its candidates are in use, then fail the second scan.
      when(storage.getNextFromStartNode('l'))
          .thenAnswer(
              call -> {
                assertTrue(engine.hasPrefilterCandidatesForTesting());
                return null;
              })
          .thenThrow(new IllegalStateException("stop"));
      engine.match(input);
      assertFalse(engine.hasPrefilterCandidatesForTesting());
      assertThrows(IllegalStateException.class, () -> engine.match(input));
      assertFalse(engine.hasPrefilterCandidatesForTesting());
      assertTrue(engine.hasConfiguredPrefilterForTesting());
    } finally {
      restoreSystemProperty("rmatch.prefilter.threshold", oldThreshold);
      restoreSystemProperty("rmatch.prefilter", oldPrefilter);
    }
  }

  private static Map<Integer, String> patterns(final int count) {
    final Map<Integer, String> patterns = new HashMap<>();
    for (int i = 0; i < count; i++) {
      patterns.put(i, "literalPattern" + i);
    }
    return patterns;
  }

  private static Map<Integer, Integer> flags(final int count) {
    final Map<Integer, Integer> flags = new HashMap<>();
    for (int i = 0; i < count; i++) {
      flags.put(i, 0);
    }
    return flags;
  }

  private static Map<String, Regexp> regexpMappings(final int count) {
    final Map<String, Regexp> mappings = new HashMap<>();
    for (int i = 0; i < count; i++) {
      mappings.put("literalPattern" + i, mock(Regexp.class));
    }
    return mappings;
  }

  private static void restoreSystemProperty(final String key, final String value) {
    if (value == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, value);
    }
  }
}
