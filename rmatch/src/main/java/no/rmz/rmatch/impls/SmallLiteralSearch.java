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
import no.rmz.rmatch.Action;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** String searches for a bounded set of case-sensitive literal terms. */
final class SmallLiteralSearch {
  // Bound the number of whole-buffer passes and the cost of matching repetitive prefixes.
  private static final int MAX_TERMS = 96;
  private static final int MAX_LENGTH = 64;
  private static final int INDEX_THRESHOLD = 32;
  private static final int BUCKET_COUNT = 1024;
  private static final int SAMPLE_COUNT = 64;
  private static final int INITIAL_REGION = 32 * 1024;
  private static final int INITIAL_WINDOW = 128;
  private static final int CANDIDATE_BATCH = 8;
  private static final int DENSE_SPAN = 2048;

  private final Regexp[] terms;
  private final Entry[] buckets;

  private record Entry(Regexp term, Entry next, Action action, int prefix) {
    // Registration is frozen before the search plan is built. Preserve the generic
    // dispatch for terms with multiple actions and for other Regexp implementations.
    Entry(final Regexp term, final Entry next) {
      this(
          term,
          next,
          term instanceof RegexpImpl t ? t.soleAction() : null,
          pair(term.getRexpString(), 0));
    }
  }

  private static int pair(final String text, final int start) {
    return (text.charAt(start) << 16) | text.charAt(start + 1);
  }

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
      if (!isLiteralEntry(word, term)) {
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

  static boolean isLiteralEntry(final String word, final Regexp term) {
    return term != null
        && term.isCompiled()
        && word.equals(term.getRexpString())
        && isLiteral(word);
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

  Consumer<RegexStringBuffer> blocks() {
    if (terms.length < 3 || terms.length >= INDEX_THRESHOLD) {
      return null;
    }
    final BlockLiteralSearch ordinary = BlockLiteralSearch.compile(terms);
    if (ordinary == null) {
      return null;
    }
    // Leave the mixed scanner unloaded for sets without a four-unit term.
    for (final Regexp term : terms) {
      if (term.getRexpString().length() == MixedLiteralSearch.SHORT_LENGTH) {
        return MixedLiteralSearch.compile(terms, ordinary);
      }
    }
    return ordinary;
  }

  // A call per position lets the JVM compile the check during short jobs.
  // A bucket may contain unrelated prefixes. Only an exact pair proves a two-unit hit.
  private void checkStart(final RegexStringBuffer input, final String text, final int start) {
    for (Entry entry = buckets[bucket(text, start)]; entry != null; entry = entry.next()) {
      if (entry.prefix() != pair(text, start)) {
        continue;
      }
      final String word = entry.term().getRexpString();
      if (word.length() == 2 || text.startsWith(word, start)) {
        if (entry.action() != null) {
          entry.action().performMatch(input, start, start + word.length());
        } else {
          entry.term().performActions(input, start, start + word.length() - 1);
        }
      }
    }
  }

  void scan(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    if (buckets != null) {
      for (int start = 0; start < text.length() - 1; start++) {
        checkStart(input, text, start);
      }
      return;
    }
    if (terms.length == 1 && useCharacterSearch(text, terms[0].getRexpString())) {
      scanCharacters(input, text, terms[0]);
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

  // Only consider a multi-unit literal with an initial outside Latin-1. Sampling affects
  // dispatch only. Either path checks the entire input, including the sampled positions.
  private static boolean useCharacterSearch(final String text, final String word) {
    final char first = word.charAt(0);
    if (word.length() < 2 || first <= 0xff) {
      return false;
    }
    final int stride = text.length() / SAMPLE_COUNT;
    int offset = stride / 2;
    for (int i = 0; i < SAMPLE_COUNT; i++, offset += stride) {
      if (text.charAt(offset) == first) {
        return false;
      }
    }
    return true;
  }

  // Only inspect actions after the whole word matches. A single frozen action
  // can receive the exclusive end directly without creating an iterator.
  private static void emitSparse(
      final Regexp term, final RegexStringBuffer input, final int hit, final int end) {
    final Action only = term instanceof RegexpImpl impl ? impl.soleAction() : null;
    if (only != null) {
      only.performMatch(input, hit, end);
    } else {
      term.performActions(input, hit, end - 1);
    }
  }

  private static void scanCharacters(
      final RegexStringBuffer input, final String text, final Regexp term) {
    final String word = term.getRexpString();
    final int first = word.charAt(0);
    final int stop = text.length() - word.length() + 1;
    int batchStart = 0;
    int candidates = 0;
    for (int from = 0; from < stop; ) {
      // Short initial calls let HotSpot optimize the character search sooner. Limit
      // candidate starts only. A word may extend past the end of the current window.
      final int to = from < INITIAL_REGION ? Math.min(stop, from + INITIAL_WINDOW) : stop;
      final int hit = text.indexOf(first, from, to);
      if (hit < 0) {
        from = to;
        continue;
      }
      // A surrogate is a candidate like any other unit. Verify the complete literal.
      if (text.startsWith(word, hit)) {
        emitSparse(term, input, hit, hit + word.length());
      }
      from = hit + 1;
      if (++candidates == CANDIDATE_BATCH) {
        if (hit - batchStart < DENSE_SPAN) {
          scanRemainder(input, text, term, from);
          return;
        }
        batchStart = from;
        candidates = 0;
      }
    }
  }

  // A later region can be dense even when the sample was sparse. Switch once for this
  // scan, resuming one unit after the last verified candidate so that overlaps survive.
  static void scanRemainder(
      final RegexStringBuffer input, final String text, final Regexp term, final int from) {
    final String word = term.getRexpString();
    for (int hit = text.indexOf(word, from); hit >= 0; hit = text.indexOf(word, hit + 1)) {
      term.performActions(input, hit, hit + word.length() - 1);
    }
  }
}
