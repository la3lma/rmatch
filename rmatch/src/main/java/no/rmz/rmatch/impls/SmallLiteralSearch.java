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
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** String searches for a bounded set of case-sensitive literal terms. */
final class SmallLiteralSearch {
  // Bound the number of whole-buffer passes and the cost of matching repetitive prefixes.
  private static final int MAX_TERMS = 96;
  private static final int MAX_LENGTH = 64;
  private static final int INDEX_THRESHOLD = 32;
  private static final int BUCKET_COUNT = 1024;
  private final Regexp[] terms;
  private final Entry[] buckets;

  private record Entry(Regexp term, Entry next) {}

  private static int bucket(final String text, final int start) {
    return ((text.charAt(start) << 5) ^ text.charAt(start + 1)) & (BUCKET_COUNT - 1);
  }

  private SmallLiteralSearch(final Regexp[] terms, final boolean canIndex) {
    this.terms = terms;
    // For dozens of terms, one pass over adjacent pairs is cheaper than repeated searches.
    if (canIndex && terms.length >= INDEX_THRESHOLD) {
      buckets = new Entry[BUCKET_COUNT];
      for (final Regexp term : terms) {
        final int key = bucket(term.getRexpString(), 0);
        buckets[key] = new Entry(term, buckets[key]);
      }
    } else {
      buckets = null;
    }
  }

  static SmallLiteralSearch compile(final Map<String, Regexp> mappings) {
    if (mappings.isEmpty() || mappings.size() > MAX_TERMS) {
      return null;
    }
    final boolean[] initials = new boolean[128];
    int distinct = 0;
    boolean canIndex = true;
    for (final var entry : mappings.entrySet()) {
      final String word = entry.getKey();
      final Regexp term = entry.getValue();
      if (term == null
          || !term.isCompiled()
          || !word.equals(term.getRexpString())
          || !isLiteral(word)) {
        return null;
      }
      canIndex &= word.length() >= 2;
      // Collisions can only make the heuristic more conservative. Keep storage bounded.
      final int first = word.charAt(0) & (initials.length - 1);
      if (!initials[first]) {
        initials[first] = true;
        distinct++;
      }
    }
    // Closely related spellings (e.g. case variants) benefit from sharing the DFA traversal.
    if (mappings.size() > 4 * distinct) {
      return null;
    }
    return new SmallLiteralSearch(mappings.values().toArray(Regexp[]::new), canIndex);
  }

  private static boolean isLiteral(final String word) {
    if (word.isEmpty() || word.length() > MAX_LENGTH) {
      return false;
    }
    for (int i = 0; i < word.length(); i++) {
      final char c = word.charAt(i);
      // Syntax characters in SurfaceRegexpParser are ASCII. Other UTF-16 units (including
      // surrogate pairs) are consumed literally, with no case folding or normalization.
      if (c < 128 && !(Character.isLetterOrDigit(c) || c == ' ' || c == '_')) {
        return false;
      }
    }
    return true;
  }

  void scan(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    if (buckets != null) {
      for (int start = 0; start < text.length() - 1; start++) {
        for (Entry entry = buckets[bucket(text, start)]; entry != null; entry = entry.next()) {
          final String word = entry.term().getRexpString();
          // The pair only chooses a bucket. Check the entire term, including the pair.
          if (text.startsWith(word, start)) {
            entry.term().performActions(input, start, start + word.length() - 1);
          }
        }
      }
      return;
    }
    // Callbacks are unordered. Resume one UTF-16 unit after each start to include overlaps.
    for (final Regexp term : terms) {
      final String word = term.getRexpString();
      for (int start = text.indexOf(word); start >= 0; start = text.indexOf(word, start + 1)) {
        term.performActions(input, start, start + word.length() - 1);
      }
    }
  }
}
