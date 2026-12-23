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

/** Probe five starts when one four-unit literal limits a set of longer terms. */
final class MixedLiteralSearch implements Consumer<RegexStringBuffer> {
  static final int SHORT_LENGTH = 4;

  private static final int MIXED_STRIDE = SHORT_LENGTH + 1;
  private static final int BATCH = 256;
  // Six bits per unit allow a wildcard row and column of equal size.
  private static final int BUCKETS = 1 << 12;

  private record Entry(Regexp term, String word, int offset, Entry next, Action action) {
    Entry(final Regexp term, final String word, final int offset, final Entry next) {
      this(term, word, offset, next, term instanceof RegexpImpl t ? t.soleAction() : null);
    }
  }

  private Entry[] heads;
  private final Regexp[] terms;
  private final Regexp shortTerm;
  private final BlockLiteralSearch ordinary;

  // The ordinary compiler has already checked eligibility and the minimum work threshold.
  static Consumer<RegexStringBuffer> compile(
      final Regexp[] terms, final BlockLiteralSearch ordinary) {
    final Regexp shortTerm = singleShortTerm(terms);
    return shortTerm == null ? ordinary : new MixedLiteralSearch(terms, shortTerm, ordinary);
  }

  private static Regexp singleShortTerm(final Regexp[] terms) {
    Regexp found = null;
    for (final Regexp term : terms) {
      final int length = term.getRexpString().length();
      if (length == MIXED_STRIDE) {
        return null;
      }
      if (length == SHORT_LENGTH) {
        if (found != null) {
          return null;
        }
        found = term;
      }
    }
    return found;
  }

  // An endpoint admits every neighbor. Measure both wildcard alignments at
  // evenly spaced probes in this input, before building either table.
  // If more than one in eight probes would admit an extra candidate,
  // use the ordinary loop. A wrong prediction can only affect speed.
  private boolean frequentEndpoints(final String text) {
    final int sample = 256;
    final int step = (text.length() - 1) / MIXED_STRIDE / sample * MIXED_STRIDE;
    if (step == 0) {
      return true;
    }
    final String word = shortTerm.getRexpString();
    final int first = word.charAt(0) & 63;
    final int last = word.charAt(SHORT_LENGTH - 1) & 63;
    int hits = 0;
    for (int i = 0; i < sample; i++) {
      final int end = i * step + MIXED_STRIDE;
      if ((text.charAt(end - 1) & 63) == last || (text.charAt(end) & 63) == first) {
        if (++hits > sample / 8) {
          return true;
        }
      }
    }
    return false;
  }

  private MixedLiteralSearch(
      final Regexp[] terms, final Regexp shortTerm, final BlockLiteralSearch ordinary) {
    this.terms = terms;
    this.shortTerm = shortTerm;
    this.ordinary = ordinary;
  }

  private Entry[] buildTable() {
    final Entry[] table = new Entry[BUCKETS];
    addEndpoints(table);
    for (final Regexp term : terms) {
      final String word = term.getRexpString();
      final int pairs = Math.min(MIXED_STRIDE, word.length() - 1);
      for (int offset = 0; offset < pairs; offset++) {
        final int key = symmetricKey(word, offset);
        table[key] = new Entry(term, word, offset, table[key]);
      }
    }
    return table;
  }

  // The pair overlaps at least one unit of the short term. Its two exterior
  // alignments admit an arbitrary preceding or following unit. Share each row
  // across all buckets, with a two-entry chain where the row and column meet.
  private void addEndpoints(final Entry[] table) {
    final String word = shortTerm.getRexpString();
    final char last = word.charAt(SHORT_LENGTH - 1);
    final int row = (last & 63) << 6;
    final int column = word.charAt(0) & 63;
    final Entry endsHere = new Entry(shortTerm, word, SHORT_LENGTH - 1, null);
    final Entry startsNext = new Entry(shortTerm, word, -1, null);
    for (int i = 0; i < 64; i++) {
      table[row | i] = endsHere;
      table[(i << 6) | column] = startsNext;
    }
    table[row | column] = new Entry(shortTerm, word, SHORT_LENGTH - 1, startsNext);
  }

  private static int symmetricKey(final String s, final int i) {
    return ((s.charAt(i) & 63) << 6) | (s.charAt(i + 1) & 63);
  }

  @Override
  public void accept(final RegexStringBuffer input) {
    // Short strings and generic buffers never reach this path.
    final String text = input.getString(0, input.getLength());
    if (frequentEndpoints(text)) {
      ordinary.accept(input);
      return;
    }
    if (heads == null) {
      heads = buildTable();
    }
    // A probe at base + 4 handles starts base..base+4 for long words and
    // base+1..base+5 for the four-unit term. Check start zero separately.
    if (text.startsWith(shortTerm.getRexpString())) {
      shortTerm.performActions(input, 0, SHORT_LENGTH - 1);
    }
    final int limit = (text.length() - 1) / MIXED_STRIDE * MIXED_STRIDE;
    int start = 0;
    while (start < limit) {
      final int end = start + Math.min(BATCH * MIXED_STRIDE, limit - start);
      if (scanFive(input, text, start, end) >= BATCH) {
        // The short term has already covered one extra start.
        for (final Regexp term : terms) {
          SmallLiteralSearch.scanRemainder(input, text, term, term == shortTerm ? end + 1 : end);
        }
        return;
      }
      start = end;
    }
    // If five units remain, the last short start lies beyond the previous probe.
    if (text.startsWith(shortTerm.getRexpString(), limit + 1)) {
      shortTerm.performActions(input, limit + 1, text.length() - 1);
    }
  }

  private int scanFive(
      final RegexStringBuffer input, final String text, final int start, final int end) {
    int checks = 0;
    // Checking two independent pairs per iteration reduces loop overhead.
    // Only a partial final batch can leave an unpaired probe.
    int base = start;
    for (; base <= end - 2 * MIXED_STRIDE; base += 2 * MIXED_STRIDE) {
      final int index = base + MIXED_STRIDE - 1;
      checks += checkFive(input, text, index);
      checks += checkFive(input, text, index + MIXED_STRIDE);
    }
    for (; base < end; base += MIXED_STRIDE) {
      checks += checkFive(input, text, base + MIXED_STRIDE - 1);
    }
    return checks;
  }

  // The wildcard row and column admit more candidates. Reject wrong endings cheaply
  // but charge even these candidates against the repetitive-input budget.
  private int checkFive(final RegexStringBuffer input, final String text, final int index) {
    int checks = 0;
    for (Entry entry = heads[symmetricKey(text, index)]; entry != null; entry = entry.next) {
      final int pos = index - entry.offset;
      final int length = entry.word.length();
      if (pos <= text.length() - length
          && text.charAt(pos + length - 1) == entry.word.charAt(length - 1)
          && text.startsWith(entry.word, pos)) {
        if (entry.action != null) {
          entry.action.performMatch(input, pos, pos + length);
        } else {
          entry.term.performActions(input, pos, pos + length - 1);
        }
      }
      checks++;
    }
    return checks;
  }
}
