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

  private final char[] word;
  private final Regexp[] spellings;

  private AsciiCaseSearch(final char[] word, final Regexp[] spellings) {
    this.word = word;
    this.spellings = spellings;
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

  private void check(final RegexStringBuffer input, final String text, final int start) {
    final int index = spelling(text, start);
    if (index >= 0) {
      spellings[index].performActions(input, start, start + word.length - 1);
    }
  }
}
