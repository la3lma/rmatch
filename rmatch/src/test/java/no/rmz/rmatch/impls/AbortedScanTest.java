/**
 * Copyright 2012. Bjørn Remseth (rmz@rmz.no).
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

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.compiler.NDFACompilerImpl;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.interfaces.RegexpFactory;
import org.junit.jupiter.api.Test;

final class AbortedScanTest {
  private static Matcher matcher(
      final String engine, final int workers, final Map<String, Regexp> registered) {
    final String previous = System.getProperty("rmatch.engine");
    try {
      System.setProperty("rmatch.engine", engine);
      final RegexpFactory factory = text -> registered.computeIfAbsent(text, RegexpImpl::new);
      final NDFACompilerImpl compiler = new NDFACompilerImpl();
      return workers == 1
          ? new MatcherImpl(compiler, factory)
          : new MultiMatcher(workers, compiler, factory);
    } finally {
      if (previous == null) {
        System.clearProperty("rmatch.engine");
      } else {
        System.setProperty("rmatch.engine", previous);
      }
    }
  }

  @Test
  void partialEndOfBufferDeliveryReleasesEveryPendingMatch() throws Exception {
    for (String engine : new String[] {"fastpath", "legacy"}) {
      final Map<String, Regexp> registered = new HashMap<>();
      final AtomicInteger calls = new AtomicInteger();
      final IllegalArgumentException expected = new IllegalArgumentException("stop");
      try (Matcher matcher = matcher(engine, 1, registered)) {
        matcher.add(
            "a+",
            (b, s, e) -> {
              if (calls.incrementAndGet() == 2) throw expected;
            });
        assertSame(
            expected,
            assertThrows(
                IllegalArgumentException.class, () -> matcher.match(RMatch.stringBuffer("aaa"))));
        assertEquals(2, calls.get());
        assertFalse(registered.get("a+").hasMatches(), engine);
        matcher.match(RMatch.stringBuffer("aaa"));
        assertEquals(5, calls.get());
        assertFalse(registered.get("a+").hasMatches(), engine);
      }
    }
  }

  @Test
  void midScanFailureReleasesOtherPatternsWhileHealthyWorkerFinishes() throws Exception {
    for (String engine : new String[] {"fastpath", "legacy"}) {
      final Map<String, Regexp> registered = new HashMap<>();
      final AssertionError expected = new AssertionError("stop");
      final AtomicInteger failures = new AtomicInteger();
      final AtomicInteger later = new AtomicInteger();
      final AtomicInteger healthy = new AtomicInteger();
      try (Matcher matcher = matcher(engine, 2, registered)) {
        // x and a+ hash to the same partition. z+ hashes to the other one.
        matcher.add(
            "x",
            (b, s, e) -> {
              if (failures.incrementAndGet() == 1) throw expected;
            });
        matcher.add("a+", (b, s, e) -> later.incrementAndGet());
        matcher.add("z+", (b, s, e) -> healthy.incrementAndGet());
        assertSame(
            expected,
            assertThrows(AssertionError.class, () -> matcher.match(RMatch.stringBuffer("xaazz"))));
        assertEquals(0, later.get());
        assertEquals(2, healthy.get());
        assertTrue(registered.values().stream().noneMatch(Regexp::hasMatches), engine);
        matcher.match(RMatch.stringBuffer("xaazz"));
        assertEquals(2, later.get());
        assertEquals(4, healthy.get());
        assertTrue(registered.values().stream().noneMatch(Regexp::hasMatches), engine);
      }
    }
  }
}
