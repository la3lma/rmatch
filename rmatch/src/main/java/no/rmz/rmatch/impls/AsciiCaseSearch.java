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

import java.util.Map;
import java.util.function.Consumer;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** One pass for every ASCII case spelling of a single four- to six-letter word. */
final class AsciiCaseSearch implements Consumer<RegexStringBuffer> {
  private static final int CASE_BIT = 0x20;
  private static final int PAIR_BITS = (CASE_BIT << 16) | CASE_BIT;

  private static final int MIN_GROUP_INPUT = 1 << 18;
  private static final int SAMPLES = 64;

  private final char[] word;
  private final Regexp[] spellings;
  private final byte[] starts = new byte[1024];

  private AsciiCaseSearch(final char[] word, final Regexp[] spellings) {
    this.word = word;
    this.spellings = spellings;
    // The last two units of the first potential match occur in every
    // alignment of this group. Bit j allows a start at group + j.
    for (int i = 0; i + 1 < word.length; i++) {
      starts[key(word[i], word[i + 1])] |= 1 << (word.length - 2 - i);
    }
  }

  static AsciiCaseSearch compile(final Map<String, Regexp> terms) {
    final int count = terms.size();
    // Smaller sets already use independent literal searches. Bound the table to 64 slots.
    if (count < 16 || count > 64 || Integer.bitCount(count) != 1) {
      return null;
    }
    final char[] word =
        template(terms.keySet().iterator().next(), Integer.numberOfTrailingZeros(count));
    if (word == null) {
      return null;
    }

    final AsciiCaseSearch plan = new AsciiCaseSearch(word, new Regexp[count]);
    for (final var entry : terms.entrySet()) {
      final String key = entry.getKey();
      if (key == null
          || key.length() != word.length
          || !SmallLiteralSearch.isLiteralEntry(key, entry.getValue())) {
        return null;
      }
      final int index = plan.spelling(key, 0);
      if (index < 0 || plan.spellings[index] != null) {
        return null;
      }
      plan.spellings[index] = entry.getValue();
    }
    // Exactly 2^length distinct indices prove that all spellings are present.
    return plan;
  }

  private static char[] template(final String key, final int length) {
    if (key == null || key.length() != length) {
      return null;
    }
    final char[] letters = key.toCharArray();
    for (int i = 0; i < length; i++) {
      letters[i] |= CASE_BIT;
      if (letters[i] < 'a' || letters[i] > 'z') {
        return null;
      }
    }
    return letters;
  }

  // Only two UTF-16 units can equal an ASCII letter after setting bit 5.
  // Keep that bit from each original unit to recover the exact registered rule.
  private int spelling(final String text, final int start) {
    int bits = 0;
    for (int j = 0; j < word.length; j++) {
      final char c = text.charAt(start + j);
      if ((c | CASE_BIT) != word[j]) {
        return -1;
      }
      bits = (bits << 1) | ((c >>> 5) & 1);
    }
    return bits;
  }

  @Override
  public void accept(final RegexStringBuffer input) {
    if (input.getLength() >= MIN_GROUP_INPUT) {
      final String text = input.getString(0, input.getLength());
      if (sparse(text)) {
        scanGroups(input, text);
        return;
      }
    }
    scanPairs(input);
  }

  // Keep the original loop and String access together. Passing a String from
  // the selector instead delayed compilation on compact input in Java 27.
  private void scanPairs(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    final int last = word.length - 1;
    final int limit = text.length() - last;
    final int first = (word[1] << 16) | word[last];
    final int second = (word[0] << 16) | word[last - 1];
    int i = 0;
    // Both possible starts cover i+1 and i+last. Compare those two units once,
    // then verify each candidate independently, including overlapping matches.
    for (; i + 1 < limit; i += 2) {
      final int pair = ((text.charAt(i + 1) << 16) | text.charAt(i + last)) | PAIR_BITS;
      if (pair == first) {
        check(input, text, i);
      }
      if (pair == second) {
        check(input, text, i + 1);
      }
    }
    if (i < limit) {
      check(input, text, i);
    }
  }

  // A lookup pays off on long inputs with few candidate pairs. Vary the
  // offset in each stratum to avoid sampling the same phase of periodic text.
  // The maximum extra offset is 2,016 in a stratum of at least 4,096 units.
  // Sampling only chooses a search loop. Both loops cover all starts.
  private boolean sparse(final String text) {
    final int stride = text.length() / SAMPLES;
    int candidates = 0;
    for (int j = 0; j < SAMPLES; ++j) {
      final int i = j * stride + j * (j + 1) / 2;
      if (starts[key(text.charAt(i), text.charAt(i + 1))] != 0 && ++candidates >= 4) {
        return false;
      }
    }
    return true;
  }

  private void scanGroups(final RegexStringBuffer input, final String text) {
    final int last = word.length - 1;
    final int limit = text.length() - last;
    // A group owns word.length - 1 starts. Each mask has at most five bits.
    int i = 0;
    final int stop = limit - last;
    while (i <= stop) {
      i = find(text, starts, i, stop, last);
      if (i > stop) {
        break;
      }
      int bits = starts[key(text.charAt(i + last - 1), text.charAt(i + last))];
      while (bits != 0) {
        check(input, text, i + Integer.numberOfTrailingZeros(bits));
        bits &= bits - 1;
      }
      i += last;
    }
    for (; i < limit; ++i) {
      check(input, text, i);
    }
  }

  // Keep the common no-hit loop independent of verification and callbacks.
  private static int find(String text, byte[] masks, int from, int stop, int step) {
    int i = from;
    for (; i <= stop; i += step) {
      if (masks[key(text.charAt(i + step - 1), text.charAt(i + step))] != 0) {
        break;
      }
    }
    return i;
  }

  // ASCII case variants share their low five bits. Aliases, including
  // non-ASCII units, only trigger extra checks against the original String.
  private static int key(char first, char second) {
    return ((first & 31) << 5) | (second & 31);
  }

  private void check(final RegexStringBuffer input, final String text, final int start) {
    final int index = spelling(text, start);
    if (index >= 0) {
      spellings[index].performActions(input, start, start + word.length - 1);
    }
  }
}
