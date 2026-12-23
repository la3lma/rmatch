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

import java.util.function.Consumer;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** Share a scan by looking up the pair common to a block of possible literal starts. */
final class BlockLiteralSearch implements Consumer<RegexStringBuffer> {
  private static final int MAX_STRIDE = 11;
  private static final int BATCH = 256;
  // Include all seven ASCII bits of the first unit and five bits of the second.
  private static final int BUCKETS = 1 << 12;
  private static final int MIN_WORK = 30;

  private record Entry(Regexp term, String word, int offset, Entry next, Action action) {
    // Actions receive an exclusive end. The general dispatcher takes an inclusive one.
    void emit(final RegexStringBuffer input, final int pos) {
      if (action != null) {
        action.performMatch(input, pos, pos + word.length());
      } else {
        term.performActions(input, pos, pos + word.length() - 1);
      }
    }
  }

  private Entry[] heads;
  private final Regexp[] terms;
  private final int stride;

  // Called only after SmallLiteralSearch has validated the entire literal set.
  static BlockLiteralSearch compile(final Regexp[] terms) {
    int stride = MAX_STRIDE;
    for (final Regexp term : terms) {
      final String word = term.getRexpString();
      stride = Math.min(stride, word.length() - 1);
      if (stride < 3) {
        return null;
      }
      for (int i = 0; i < word.length(); i++) {
        if (word.charAt(i) > 127) {
          return null;
        }
      }
    }
    // Few terms or a short stride make independent JDK searches cheaper.
    if (terms.length * stride < MIN_WORK) {
      return null;
    }
    return new BlockLiteralSearch(terms, stride);
  }

  private BlockLiteralSearch(final Regexp[] terms, final int stride) {
    this.terms = terms;
    this.stride = stride;
  }

  private Entry[] buildTable() {
    final Entry[] table = new Entry[BUCKETS];
    for (final Regexp term : terms) {
      final String word = term.getRexpString();
      // Registration is frozen before the first scan. Share the single action
      // across all offsets, keeping the dispatcher for other terms.
      final Action action = term instanceof RegexpImpl t ? t.soleAction() : null;
      for (int offset = 0; offset < stride; offset++) {
        final int key = key(word, offset);
        table[key] = new Entry(term, word, offset, table[key], action);
      }
    }
    return table;
  }

  private static int key(final String s, final int i) {
    return ((s.charAt(i) & 127) << 5) | (s.charAt(i + 1) & 31);
  }

  @Override
  public void accept(final RegexStringBuffer input) {
    // Short strings and generic buffers never reach this path.
    if (heads == null) {
      heads = buildTable();
    }
    final String text = input.getString(0, input.getLength());
    final int limit = text.length() - stride;
    int start = 0;
    while (start < limit) {
      // Batches own disjoint starts. In the final partial block the remaining
      // starts are too late for even the shortest word to fit.
      final int end = start + Math.min(BATCH * stride, limit - start);
      if (scanBatch(input, text, start, end) >= BATCH) {
        // Repetitive text can make whole buckets candidates. Every start before end is done.
        for (final Regexp term : terms) {
          SmallLiteralSearch.scanRemainder(input, text, term, end);
        }
        return;
      }
      start = end;
    }
  }

  private int scanBatch(
      final RegexStringBuffer input, final String text, final int start, final int end) {
    int checks = 0;
    for (int base = start; base < end; base += stride) {
      checks += check(input, text, base + stride - 1);
    }
    return checks;
  }

  // Every word has at least stride + 1 units. Every match starting in this block
  // therefore covers the probed pair. The offset identifies its unique start.
  private int check(final RegexStringBuffer input, final String text, final int index) {
    int checks = 0;
    for (Entry entry = heads[key(text, index)]; entry != null; entry = entry.next) {
      final int pos = index - entry.offset;
      if (text.startsWith(entry.word, pos)) {
        entry.emit(input, pos);
      }
      checks++;
    }
    return checks;
  }
}
