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
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** Filter pairs of adjacent starts for a single three-unit literal in large strings. */
final class TripleSearch implements Consumer<RegexStringBuffer> {
  // Keep the buffer small enough for short scans. Each step covers two starts.
  private static final int BLOCK = 48;
  private static final int SAMPLES = 32;
  private final Regexp term;
  private final int prefix;
  private final int suffix;
  private final char first;
  private final char last;

  TripleSearch(final Regexp term) {
    this.term = term;
    final String word = term.getRexpString();
    first = word.charAt(0);
    last = word.charAt(2);
    prefix = (first << 16) | word.charAt(1);
    suffix = (word.charAt(1) << 16) | last;
  }

  static boolean accepts(final String word) {
    return word.length() == 3 && (word.charAt(0) | word.charAt(1) | word.charAt(2)) <= 127;
  }

  @Override
  public void accept(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    final int from = usePairs(text) ? scanPairs(input, text) : 0;
    final String word = term.getRexpString();
    for (int hit = text.indexOf(word, from); hit >= 0; hit = text.indexOf(word, hit + 1)) {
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
  private int scanPairs(final RegexStringBuffer input, final String text) {
    final int limit = text.length() - 2;
    final char[] chars = new char[BLOCK + 2];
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
    return start;
  }

  // Two consecutive starts share a pair. A match at the first requires
  // the suffix there. A match at the second requires the prefix there.
  private static boolean possible(final char[] chars, final int prefix, final int suffix) {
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
        term.performActions(input, start + i, start + i + 2);
      }
      if (pair == prefix && chars[i + 3] == last) {
        term.performActions(input, start + i + 1, start + i + 3);
      }
    }
  }
}
