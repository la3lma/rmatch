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

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/** A bounded Aho-Corasick automaton for frozen, case-sensitive ASCII word dictionaries. */
final class PackedDictionary {
  // Each row is 128 bytes. Reserve the sign bit for transitions that emit matches.
  private static final int BITS = 6;
  private static final int WIDTH = 1 << BITS;
  private static final int STATE_MASK = Short.MAX_VALUE;
  private static final int SMALL_STATES = 8192;
  private static final int LARGE_STATES = STATE_MASK + 1;
  private static final int MAX_UNITS = 262144;

  // All other UTF-16 units use column zero, which always transitions to the root.
  private static final byte[] LETTERS = new byte[Character.MAX_VALUE + 1];

  static {
    int p = 0;
    for (char c = 'A'; c <= 'Z'; c++) LETTERS[c] = (byte) ++p;
    for (char c = 'a'; c <= 'z'; c++) LETTERS[c] = (byte) ++p;
    for (char c = '0'; c <= '9'; c++) LETTERS[c] = (byte) ++p;
    LETTERS['_'] = (byte) ++p;
  }

  private record Hit(Regexp term, int length, Hit next, Action action) {
    Hit(Regexp term, int length, Hit next) {
      this(term, length, next, term instanceof RegexpImpl t ? t.soleAction() : null);
    }
  }

  private final short[] table;
  private final Hit[] hits;
  private final byte[] pairs;

  /** Return null to use the existing sparse index when a bound or alphabet check fails. */
  static PackedDictionary build(Map<Integer, Regexp> words, boolean large) {
    int bound = stateBound(words, large);
    if (bound == 0) return null;
    Trie trie = new Trie(bound);
    byte[] pairs = large ? null : new byte[WIDTH * WIDTH];
    for (Regexp term : words.values()) {
      if (!trie.insert(term)) return null;
      if (pairs != null) pairs[key(term.getRexpString(), 0)] = 1;
    }
    return new PackedDictionary(trie, pairs);
  }

  private static int stateBound(Map<Integer, Regexp> words, boolean large) {
    int limit = large ? LARGE_STATES : SMALL_STATES;
    if (words.size() >= limit) return 0;
    int units = 0;
    for (Regexp term : words.values()) {
      String word = term.getRexpString();
      if (word == null || word.length() < 2 || word.length() > MAX_UNITS - units) return 0;
      units += word.length();
    }
    if (!large && units >= SMALL_STATES) return 0;
    return Math.min(limit, units + 1);
  }

  /** Count distinct prefixes before allocating dense rows. Discard the sparse edges after build. */
  private static final class Trie {
    private final short[] child;
    private final short[] sibling;
    private final byte[] edge;
    private final Hit[] outputs;
    private int count = 1;

    Trie(int bound) {
      child = new short[bound];
      sibling = new short[bound];
      edge = new byte[bound];
      outputs = new Hit[bound];
    }

    boolean insert(Regexp term) {
      String word = term.getRexpString();
      int state = 0;
      for (int i = 0; i < word.length(); i++) {
        byte c = LETTERS[word.charAt(i)];
        if (c == 0) return false;
        int next = child[state];
        while (next != 0 && edge[next] != c) next = sibling[next];
        if (next == 0) {
          if (count == child.length) return false;
          next = count++;
          sibling[next] = child[state];
          child[state] = (short) next;
          edge[next] = c;
        }
        state = next;
      }
      outputs[state] = new Hit(term, word.length(), outputs[state]);
      return true;
    }
  }

  private PackedDictionary(Trie trie, byte[] pairs) {
    int count = trie.count;
    short[] child = trie.child, sibling = trie.sibling;
    byte[] edge = trie.edge;
    this.pairs = pairs;
    hits = Arrays.copyOf(trie.outputs, count);
    table = new short[count * WIDTH];
    int[] failure = new int[count], queue = new int[count];
    int length = 0;
    // Root children never emit a match: every word has at least two letters.
    for (int a = child[0]; a != 0; a = sibling[a]) {
      queue[length++] = a;
      table[edge[a]] = (short) a;
    }
    // In breadth-first order, copy the completed fallback row, then override
    // the explicit edges. Share suffix chains rather than copying every match.
    for (int i = 0; i < length; i++) {
      int state = queue[i];
      int fallback = failure[state] << BITS;
      System.arraycopy(table, fallback, table, state << BITS, WIDTH);
      for (int a = child[state]; a != 0; a = sibling[a]) {
        queue[length++] = a;
        int suffix = table[fallback | edge[a]] & STATE_MASK;
        failure[a] = suffix;
        Hit head = hits[suffix];
        for (Hit h = hits[a]; h != null; h = h.next) head = new Hit(h.term, h.length, head);
        hits[a] = head;
        table[(state << BITS) | edge[a]] = (short) (a | (head == null ? 0 : Short.MIN_VALUE));
      }
    }
  }

  // A low-bit collision only causes an extra lookup. The table checks the full character.
  private static int key(String text, int i) {
    return ((text.charAt(i) << BITS) + (text.charAt(i + 1) & (WIDTH - 1))) & (WIDTH * WIDTH - 1);
  }

  boolean replacesPrefilter() {
    return pairs == null;
  }

  void scan(RegexStringBuffer input) {
    String text = input.getString(0, input.getLength());
    if (pairs == null) {
      scanDense(input, text);
      return;
    }
    int state = 0;
    int last = text.length() - 1;
    for (int i = 0; i <= last; i++) {
      if (state == 0) {
        // Skipping is safe only at the root, with no partial match in progress.
        while (i < last && pairs[key(text, i)] == 0) i++;
        if (i >= last) return;
      }
      state = table[(state << BITS) | LETTERS[text.charAt(i)]];
      if (state < 0) {
        state &= STATE_MASK;
        emit(input, state, i);
      }
    }
  }

  // Large dictionaries cover most initial pairs. Avoid a second lookup in the hot loop.
  private void scanDense(RegexStringBuffer input, String text) {
    short[] states = table;
    byte[] letters = LETTERS;
    int state = 0;
    int length = text.length();
    for (int i = 0; i < length; i++) {
      state = states[(state << BITS) | letters[text.charAt(i)]];
      if (state < 0) {
        state &= STATE_MASK;
        emit(input, state, i);
      }
    }
  }

  private void emit(RegexStringBuffer input, int state, int end) {
    Hit h = hits[state];
    do {
      // Action uses an exclusive end, while Regexp expects an inclusive end.
      if (h.action != null) h.action.performMatch(input, end + 1 - h.length, end + 1);
      else h.term.performActions(input, end + 1 - h.length, end);
      h = h.next;
    } while (h != null);
  }

  /** Reuse the same index for the general engine on short strings and other buffers. */
  void collectCandidates(String text, Map<Integer, Set<Regexp>> positions) {
    int state = 0;
    for (int i = 0; i < text.length(); i++) {
      state = table[(state << BITS) | LETTERS[text.charAt(i)]];
      if (state < 0) {
        state &= STATE_MASK;
        for (Hit h = hits[state]; h != null; h = h.next) {
          positions.computeIfAbsent(i + 1 - h.length, k -> new HashSet<>()).add(h.term);
        }
      }
    }
  }
}
