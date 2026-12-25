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
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.internal.TripleBuffer;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** Scan a single three-unit ASCII literal and retain overlapping hits. */
final class TripleSearch implements Consumer<RegexStringBuffer> {
  // Keep the buffer small enough for short scans. Each step covers two starts.
  private static final int BLOCK = 48;
  private static final int SAMPLES = 32;
  private final boolean pairFilter;
  private final Action action;
  private final int step;
  private final Regexp term;
  private final int prefix;
  private final int suffix;
  private final char first;
  private final char last;

  TripleSearch(final Regexp term) {
    this(term, true);
  }

  TripleSearch(final Regexp term, final boolean pairFilter) {
    this.term = term;
    // MatcherImpl freezes registration before choosing the search plan.
    action = term instanceof RegexpImpl t ? t.soleAction() : null;
    this.pairFilter = pairFilter;
    final String word = term.getRexpString();
    first = word.charAt(0);
    last = word.charAt(2);
    // A two-unit overlap requires all three units to be equal. A one-unit
    // overlap requires equal ends. All other words can skip the entire hit.
    step = first != last ? 3 : first == word.charAt(1) ? 1 : 2;
    prefix = (first << 16) | word.charAt(1);
    suffix = (word.charAt(1) << 16) | last;
  }

  void scanArray(final TripleBuffer input) {
    input.forEachTriple(term.getRexpString(), hit -> emit(input, hit));
  }

  @Override
  public void accept(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    if (pairFilter && usePairs(text)) {
      scanPairs(input, text);
      return;
    }
    final String word = term.getRexpString();
    for (int hit = text.indexOf(word); hit >= 0; hit = text.indexOf(word, hit + step)) {
      emit(input, hit);
    }
  }

  // A dense run of candidate pairs can still contain few real matches.
  // Require four verified hits nearby before checking unfiltered blocks.
  private void scanAdaptive(
      final RegexStringBuffer input,
      final String text,
      final String word,
      final int from,
      final char[] chars) {
    int batch = from;
    int hits = 0;
    int next = from;
    for (int hit = text.indexOf(word, next); hit >= 0; hit = text.indexOf(word, next)) {
      emit(input, hit);
      next = hit + step;
      if (++hits == 4) {
        if (hit - batch < 1024) {
          // Limit the work if the input turns sparse. The next indexOf
          // owns the first unprocessed start, including any partial block.
          final int stop = next + Math.min(text.length() - 2 - next, 16_384);
          while (next <= stop - BLOCK) {
            text.getChars(next, next + BLOCK + 2, chars, 0);
            scanBlock(chars, input, next);
            next += BLOCK;
          }
        }
        batch = next;
        hits = 0;
      }
    }
  }

  private void emit(final Buffer input, final int hit) {
    if (action != null) {
      action.performMatch(input, hit, hit + 3);
    } else {
      term.performActions(input, hit, hit + 2);
    }
  }

  // The mixed-encoding JDK search benefits when the first character is common.
  // For compact text require a much denser initial before paying for the copy.
  // Sampling only chooses an algorithm. Both searches cover the entire input.
  private boolean usePairs(final String text) {
    final int stride = text.length() / SAMPLES;
    if (stride < 2) {
      return false;
    }
    int initials = 0;
    int units = 0;
    for (int i = 0; i < SAMPLES; i++) {
      final char c = text.charAt(i * stride);
      units |= c;
      if (c == first) {
        initials++;
      }
    }
    if (initials < 2 || (units <= 0xff && initials < SAMPLES / 2)) {
      return false;
    }
    for (int i = 0; i < SAMPLES; i++) {
      final int offset = i * stride + stride / 2;
      final int pair = (text.charAt(offset) << 16) | text.charAt(offset + 1);
      if (pair == prefix || pair == suffix) {
        return false;
      }
    }
    return true;
  }

  // Copy only a fixed-size window. Two extra units cover matches beginning
  // at the last two starts in a block. The next block owns the following start.
  private void scanPairs(final RegexStringBuffer input, final String text) {
    final char[] chars = new char[BLOCK + 2];
    final int limit = text.length() - 2;
    int start = 0;
    int batch = 0;
    int candidates = 0;
    while (start <= limit - BLOCK) {
      text.getChars(start, start + BLOCK + 2, chars, 0);
      if (possible(chars, prefix, suffix)) {
        // A later region can be dense even when the sample was sparse.
        if (++candidates == 4) {
          if (start - batch < 16 * BLOCK) {
            break;
          }
          batch = start;
          candidates = 0;
        }
        scanBlock(chars, input, start);
      }
      start += BLOCK;
    }
    scanAdaptive(input, text, term.getRexpString(), start, chars);
  }

  // Two consecutive starts share a pair. A match at the first requires
  // the suffix there. A match at the second requires the prefix there.
  private static boolean possible(final char[] chars, final int prefix, final int suffix) {
    // Repeated units such as "aaa" only need one comparison per pair.
    if (prefix == suffix) {
      for (int i = 0; i < BLOCK; i += 2) {
        if (((chars[i + 1] << 16) | chars[i + 2]) == prefix) {
          return true;
        }
      }
      return false;
    }
    for (int i = 0; i < BLOCK; i += 2) {
      final int pair = (chars[i + 1] << 16) | chars[i + 2];
      if (pair == prefix || pair == suffix) {
        return true;
      }
    }
    return false;
  }

  // Check both positions independently. For example, "aaaa" contains two "aaa" hits.
  private void scanBlock(final char[] chars, final RegexStringBuffer input, final int start) {
    for (int i = 0; i < BLOCK; i += 2) {
      final int pair = (chars[i + 1] << 16) | chars[i + 2];
      if (pair == suffix && chars[i] == first) {
        emit(input, start + i);
      }
      if (pair == prefix && chars[i + 3] == last) {
        emit(input, start + i + 1);
      }
    }
  }
}
