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
package no.rmz.rmatch.compiler;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/**
 * A small set of fixed-width fields, optionally containing one delimited run. A mandatory substring
 * at a known offset identifies candidate starts. The surface parser supplies all character sets and
 * expands exact counted repetitions, just as it does for the NDFA.
 */
public final class FieldSearch {
  private static final int MAX_RULES = 16;
  private static final int MAX_WIDTH = 128;
  private static final int MAX_SOURCE_LENGTH = 512;
  private static final int ASCII_SIZE = 128;
  private final List<Rule> rules;

  private FieldSearch(final List<Rule> rules) {
    this.rules = List.copyOf(rules);
  }

  /** Return null if even one expression needs the general matcher. */
  public static FieldSearch compile(final Map<String, Regexp> mappings) {
    if (mappings.isEmpty() || mappings.size() > MAX_RULES) {
      return null;
    }
    final List<Rule> rules = new ArrayList<>();
    for (final var entry : mappings.entrySet()) {
      final Regexp regexp = entry.getValue();
      final String pattern = entry.getKey();
      if (regexp == null
          || pattern.length() > MAX_SOURCE_LENGTH
          || !pattern.equals(regexp.getRexpString())
          || pattern.startsWith("(?")) {
        return null;
      }
      final Builder builder = new Builder();
      try {
        new SurfaceRegexpParser(builder).parse(pattern);
      } catch (RegexpParserException | UnsupportedOperationException ex) {
        return null;
      }
      final Rule rule = builder.build(regexp);
      if (rule == null) {
        return null;
      }
      rules.add(rule);
    }
    return new FieldSearch(rules);
  }

  /** Report all overlapping starts directly. The callback contract permits any order. */
  public void scan(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    for (final Rule rule : rules) {
      rule.scan(input, text);
    }
  }

  private record Rule(Regexp regexp, BitSet[] atoms, int repeat, String key, int offset) {
    void scan(final RegexStringBuffer input, final String text) {
      final int limit = text.length() - atoms.length + offset;
      for (int from = offset; from <= limit; ) {
        final int hit =
            key.length() == 1 ? text.indexOf(key.charAt(0), from) : text.indexOf(key, from);
        if (hit < 0 || hit > limit) {
          return;
        }
        final int start = hit - offset;
        final int end = verify(text, start);
        if (end >= 0) {
          regexp.performActions(input, start, end - 1);
        }
        from = hit + 1;
      }
    }

    private int verify(final String text, final int start) {
      int pos = start;
      for (int i = 0; i < atoms.length; i++) {
        final BitSet atom = atoms[i];
        if (pos == text.length() || !atom.get(text.charAt(pos))) {
          return -1;
        }
        pos++;
        if (i == repeat) {
          while (pos < text.length() && atom.get(text.charAt(pos))) {
            pos++;
          }
        }
      }
      return pos;
    }
  }

  private static final class Builder implements AbstractRegexBuilder {
    private final List<BitSet> atoms = new ArrayList<>();
    private BitSet current;
    private int repeat = -1;
    private boolean hasSet;

    private Rule build(final Regexp regexp) {
      if (!hasSet || atoms.size() < 2 || !isDelimited()) {
        return null;
      }
      return anchoredRule(regexp);
    }

    private boolean isDelimited() {
      if (repeat < 0) {
        return true;
      }
      // A run cannot restart inside itself, and must end before the next atom.
      // This bounds verification work and proves each start has at most one possible end.
      final BitSet run = atoms.get(repeat);
      return repeat > 0
          && repeat + 1 < atoms.size()
          && !run.intersects(atoms.get(repeat - 1))
          && !run.intersects(atoms.get(repeat + 1));
    }

    private Rule anchoredRule(final Regexp regexp) {
      // Only the portion before a variable run has a constant offset from the start.
      // Choose its longest contiguous sequence of singletons as the search key.
      final int fixed = repeat < 0 ? atoms.size() : repeat;
      int offset = 0;
      int length = 0;
      int run = 0;
      for (int i = 0; i < fixed; i++) {
        run = atoms.get(i).cardinality() == 1 ? run + 1 : 0;
        if (run > length) {
          length = run;
          offset = i + 1 - run;
        }
      }
      if (length == 0) {
        return null;
      }
      final StringBuilder key = new StringBuilder(length);
      for (int i = offset; i < offset + length; i++) {
        key.append((char) atoms.get(i).nextSetBit(0));
      }
      return new Rule(regexp, atoms.toArray(BitSet[]::new), repeat, key.toString(), offset);
    }

    private void push(final BitSet atom) {
      if (atoms.size() >= MAX_WIDTH || atom.length() > ASCII_SIZE || atom.isEmpty()) {
        throw new UnsupportedOperationException();
      }
      atoms.add(atom);
    }

    @Override
    public void addString(final String str) {
      for (int i = 0; i < str.length(); i++) {
        final BitSet literal = new BitSet();
        literal.set(str.charAt(i));
        push(literal);
      }
    }

    @Override
    public void startCharSet() {
      hasSet = true;
      current = new BitSet();
    }

    @Override
    public void addToCharSet(final String chars) {
      for (int i = 0; i < chars.length(); i++) {
        current.set(chars.charAt(i));
      }
    }

    @Override
    public void addRangeToCharSet(final char from, final char to) {
      // The general compiler can represent an empty descending range.
      if (from > to || to >= ASCII_SIZE) {
        throw new UnsupportedOperationException();
      }
      current.set(from, to + 1);
    }

    @Override
    public void endCharSet() {
      push(current);
    }

    @Override
    public void addOptionalOnceOrMulti() {
      if (repeat != -1 || atoms.isEmpty()) {
        throw new UnsupportedOperationException();
      }
      repeat = atoms.size() - 1;
    }

    @Override
    public void addAnyChar() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void invertCharSet() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void addBeginningOfLine() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void addEndOfLine() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void addWordBoundary() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void addNonWordBoundary() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void addOptionalSingular() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void addOptionalZeroOrMulti() {
      throw new UnsupportedOperationException();
    }

    @Override
    public void separateAlternatives() {
      throw new UnsupportedOperationException();
    }
  }
}
