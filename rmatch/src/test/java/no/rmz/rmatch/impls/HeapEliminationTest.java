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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import org.junit.jupiter.api.Test;

/** Public behavior of the general engine when one expression has several live starts. */
final class HeapEliminationTest {
  private static String hit(String label, long start, long end, String text) {
    return label + "@" + start + "-" + end + "=" + text;
  }

  @Test
  void everyStartKeepsItsOwnLastFinalEndAndActions() throws Exception {
    // The two identical expressions get distinct actions. Register each action twice to
    // check that registration identity and candidate identity remain independent.
    final List<String> rules = List.of("a+", "a+(bc)?", "a+(bc)?", "b+");
    for (int workers : new int[] {1, 2}) {
      try (Matcher matcher = RMatch.newMatcher(workers)) {
        final var actual = new ConcurrentLinkedQueue<String>();
        for (int i = 0; i < rules.size(); i++) {
          final String label = "action" + i;
          final Action action = (b, s, e) -> actual.add(hit(label, s, e, b.getString(s, e)));
          matcher.add(rules.get(i), action);
          matcher.add(rules.get(i), action);
        }

        // An unfinished "bc" falls back to the last final end, both at a separator and at EOF.
        for (String text : List.of("aaabc!aab!aaab", "", "bb", "aaaa", "aaabc", "a!b!a")) {
          final List<String> expected = new ArrayList<>();
          for (int i = 0; i < rules.size(); i++) {
            final var oracle = Pattern.compile(rules.get(i)).matcher(text);
            // Greedy, nonempty rules. Try every start to preserve overlapping matches.
            for (int start = 0; start < text.length(); start++) {
              if (oracle.region(start, text.length()).lookingAt()) {
                expected.add(hit("action" + i, start, oracle.end(), oracle.group()));
              }
            }
          }
          actual.clear();
          matcher.match(RMatch.stringBuffer(text));
          assertEquals(
              expected.stream().sorted().toList(),
              actual.stream().sorted().toList(),
              "workers=" + workers + ", input=" + text);
        }
      }
    }
  }

  @Test
  void abortedDeliveryCannotLeakOldStartsIntoAnotherBuffer() throws Exception {
    for (int workers : new int[] {1, 2}) {
      try (Matcher matcher = RMatch.newMatcher(workers)) {
        final Buffer first = RMatch.stringBuffer("aaaaaa");
        final Buffer next = RMatch.stringBuffer("!aa!");
        final var stop = new IllegalStateException("stop during end-of-input delivery");
        final var calls = new AtomicInteger();
        final var hits = new ConcurrentLinkedQueue<String>();
        matcher.add(
            "a+",
            (b, s, e) -> {
              if (b == first) {
                if (calls.incrementAndGet() == 2) throw stop;
              } else {
                assertSame(next, b);
                hits.add(hit("a+", s, e, b.getString(s, e)));
              }
            });
        assertSame(stop, assertThrows(IllegalStateException.class, () -> matcher.match(first)));
        assertEquals(2, calls.get());
        matcher.match(next);
        assertEquals(List.of("a+@1-3=aa", "a+@2-3=a"), hits.stream().sorted().toList());
      }
    }
  }
}
