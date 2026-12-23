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
import no.rmz.rmatch.Action;
import no.rmz.rmatch.utils.RegexStringBuffer;
import org.junit.jupiter.api.Test;

final class DenseTripleTest {
  @Test
  void handlesOverlapsAcrossTheTransitionAndStopsAtTheLastLegalStart() {
    for (String word : List.of("aaa", "aba", "the")) {
      final RegexpImpl term = new RegexpImpl(word);
      final List<Long> hits = new ArrayList<>();
      final Action action =
          (buffer, start, end) -> {
            assertEquals(word, buffer.getString(start, end));
            hits.add(start);
          };
      term.add(action);
      term.add(action);
      for (boolean pairs : List.of(false, true)) {
        final TripleSearch search = new TripleSearch(term, pairs);
        for (int tail = 0; tail < 3; tail++) {
          String repeated = word.equals("aba") ? "ab".repeat(30) : word.repeat(20);
          String alias = (char) (word.charAt(0) | 0x8000) + word.substring(1);
          String text = repeated + "|" + alias + "~".repeat(65536 + tail) + word;
          List<Long> wanted = new ArrayList<>();
          for (int i = 0; i + 3 <= text.length(); i++) {
            if (text.startsWith(word, i)) {
              wanted.add((long) i);
            }
          }
          hits.clear();
          search.accept(new RegexStringBuffer(text));
          assertEquals(wanted, hits);
        }
      }
    }
  }

  @Test
  void crossesTheFilterAndDenseBlockBoundariesWithoutSkippingOverlaps() {
    final StringBuilder text = new StringBuilder("~".repeat(65536));
    // A mixed sample with common initials selects the pair filter.
    text.setCharAt(0, '\uFEFF');
    text.setCharAt(2048, 'a');
    text.setCharAt(4096, 'a');
    // The fourth candidate block starts at 144. Four nearby matches then
    // switch to a dense run at 190. Place overlapping hits at both edges.
    final List<Long> starts =
        List.of(8L, 56L, 104L, 152L, 164L, 176L, 188L, 190L, 236L, 238L, 16556L, 16558L, 65533L);
    for (long i : starts) {
      text.replace((int) i, (int) i + 3, "aba");
    }
    final RegexpImpl term = new RegexpImpl("aba");
    final List<Long> hits = new ArrayList<>();
    final IllegalStateException stop = new IllegalStateException("stop inside block");
    term.add(
        (buffer, start, end) -> {
          assertEquals(start + 3, end);
          hits.add(start);
          if (start == 236 && hits.size() == 9) {
            throw stop;
          }
        });
    final TripleSearch search = new TripleSearch(term, true);
    final RegexStringBuffer buffer = new RegexStringBuffer(text.toString());
    assertSame(stop, assertThrows(IllegalStateException.class, () -> search.accept(buffer)));
    assertEquals(starts.subList(0, 9), hits);
    search.accept(buffer);
    assertEquals(starts, hits.subList(9, hits.size()));
  }

  @Test
  void abortWithMultipleActionsDoesNotCarryOverToNextScan() {
    final RegexpImpl term = new RegexpImpl("abc");
    final List<Long> left = new ArrayList<>();
    final List<Long> right = new ArrayList<>();
    final IllegalStateException stop = new IllegalStateException("intentional abort");
    term.add((buffer, start, end) -> left.add(start));
    term.add(
        (buffer, start, end) -> {
          right.add(start);
          if (right.size() == 7) {
            throw stop;
          }
        });
    final TripleSearch search = new TripleSearch(term);
    final RegexStringBuffer buf = new RegexStringBuffer("abc".repeat(12) + "~".repeat(65536));
    assertSame(stop, assertThrows(IllegalStateException.class, () -> search.accept(buf)));
    assertEquals(7, right.size());
    search.accept(new RegexStringBuffer("~".repeat(65536)));
    assertEquals(7, right.size());
    search.accept(buf);
    assertEquals(19, right.size());
    for (int i = 0; i < 12; i++) {
      assertEquals(i * 3L, left.get(left.size() - 12 + i));
      assertEquals(i * 3L, right.get(7 + i));
    }
  }
}
