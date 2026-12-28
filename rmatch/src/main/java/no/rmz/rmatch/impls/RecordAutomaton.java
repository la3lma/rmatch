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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.compiler.NDFACompilerImpl;
import no.rmz.rmatch.interfaces.AssertionEdge;
import no.rmz.rmatch.interfaces.NDFANode;
import no.rmz.rmatch.interfaces.Regexp;

/**
 * Lazy subset construction for Boolean record searches. Paths reaching the same NDFA node at the
 * same offset have identical futures, regardless of their starts. One serialized owner.
 */
public final class RecordAutomaton {
  private static final int END = 128;
  private static final int BEGIN = 0;
  private static final int WORD = 1;
  private static final int OTHER = 2;
  // Bound the lazy DFA independently of record length. At most 16.125 MiB of int cells,
  // plus a separate budget for references to NDFA positions and output IDs.
  private static final int MAX_STATES = 1 << 15;
  private static final int MAX_ENTRIES = 1 << 20;

  // Cache the immutable graph edges once. The two marks belong to separate work lists:
  // a node may occur both before and after consuming the same character.
  private static final class Position implements Comparable<Position> {
    final NDFANode node;
    final NDFANode[] epsilon;
    final AssertionEdge[] tests;
    boolean visited;
    boolean reached;

    Position(final NDFANode node) {
      this.node = node;
      epsilon = node.getEpsilons().toArray(NDFANode[]::new);
      tests = node.getAssertionEdges().toArray(AssertionEdge[]::new);
    }

    @Override
    public int compareTo(final Position other) {
      return node.compareTo(other.node);
    }
  }

  // Output belongs to the boundary just crossed. Include it in the key so equal future subsets
  // with different matches may share subsequent transitions without losing any rule IDs.
  private static final class State {
    final int previous;
    final Position[] nodes;
    final int[] matches;
    int row;

    State(final int previous, final Position[] nodes, final int[] matches) {
      this.previous = previous;
      this.nodes = nodes;
      this.matches = matches;
    }

    @Override
    public int hashCode() {
      return 31 * (31 * previous + Arrays.hashCode(nodes)) + Arrays.hashCode(matches);
    }

    @Override
    public boolean equals(final Object obj) {
      return obj instanceof State other
          && previous == other.previous
          && Arrays.equals(nodes, other.nodes)
          && Arrays.equals(matches, other.matches);
    }
  }

  private final Map<Regexp, List<Integer>> ids = new IdentityHashMap<>();
  private final Map<NDFANode, Position> positions = new IdentityHashMap<>();
  private final List<Position> roots = new ArrayList<>();
  private final Position[][] starts = new Position[3 * END][];
  private final List<Position> work = new ArrayList<>();
  private final List<Position> reached = new ArrayList<>();
  private final List<Integer> matches = new ArrayList<>();
  private final Map<State, State> states = new HashMap<>();
  private final State initial = new State(BEGIN, new Position[0], null);
  private int entries;

  // Each row holds the 128 ASCII transitions and an end-of-record sentinel. A zero cell is
  // uncomputed. Negative offsets identify transitions that also emit rule IDs.
  private static final int STRIDE = END + 1;
  private State[] rows = new State[16];
  private int[] table = new int[rows.length * STRIDE];

  /** Compile each translated expression once and preserve every original rule index. */
  public RecordAutomaton(final Map<String, List<Integer>> patterns) throws RegexpParserException {
    initial.row = STRIDE;
    rows[1] = initial;
    for (final var group : patterns.entrySet()) {
      final Regexp regexp = new RegexpImpl(group.getKey());
      // The record compiler builds a self-contained NDFA and needs no regexp storage.
      roots.add(position(NDFACompilerImpl.forRecords().compile(regexp, null)));
      ids.put(regexp, group.getValue());
    }
  }

  private Position position(final NDFANode node) {
    return positions.computeIfAbsent(node, Position::new);
  }

  /** Check and consume each input character once. Only the synthetic last step may use END. */
  public BitSet match(final String record) {
    final BitSet hits = new BitSet();
    State pending = initial;
    int row = initial.row;
    int[] transitions = table;
    for (int i = 0; i < record.length(); i++) {
      final int ch = checked(record.charAt(i));
      final int offset = transitions[row + ch];
      if (offset > 0) {
        row = offset;
      } else {
        pending = resolve(pending, row, ch, offset, hits);
        row = pending.row;
        transitions = table; // A miss may have grown the table.
      }
    }
    final int end = transitions[row + END];
    if (end <= 0) resolve(pending, row, END, end, hits);
    return hits;
  }

  private static int checked(final char ch) {
    if (ch >= END || ch == '\n') throw new IllegalArgumentException("Expected one ASCII record");
    return ch;
  }

  // Row zero is never populated. Uncached paths therefore take this same slow path until
  // they rejoin a known subset. Only those paths need to retain the last explicit state.
  private State resolve(
      final State pending, final int row, final int ch, final int offset, final BitSet hits) {
    final State next =
        offset < 0 ? rows[-offset / STRIDE] : advance(row == 0 ? pending : rows[row / STRIDE], ch);
    if (next.matches != null) {
      for (final int id : next.matches) hits.set(id);
    }
    return next;
  }

  private void restart(final int previous, final boolean boundary, final int ch) {
    // Restart at this offset, even when a longer path from an earlier start is still active.
    final int index = previous * END + ch;
    if (starts[index] == null) {
      // Every accepted rule consumes input. Starting here cannot itself emit a match.
      roots.forEach(this::visit);
      expand(previous, boundary, ch);
      if (reached.size() <= MAX_ENTRIES - entries) {
        starts[index] = reached.toArray(Position[]::new);
        entries += reached.size();
      }
    } else {
      for (final Position p : starts[index]) reach(p);
    }
  }

  private State advance(final State state, final int ch) {
    final int previous = state.previous;
    final int kind = isWord(ch) ? WORD : OTHER;
    final boolean boundary = (previous == WORD) != (kind == WORD);
    if (ch != END) restart(previous, boundary, ch);
    for (final Position p : state.nodes) visit(p);
    expand(previous, boundary, ch);
    final Position[] nodes = reached.toArray(Position[]::new);
    for (final Position p : nodes) p.reached = false;
    reached.clear();
    Arrays.sort(nodes);
    final int[] hits =
        matches.isEmpty() ? null : matches.stream().mapToInt(Integer::intValue).sorted().toArray();
    matches.clear();
    final State target = intern(new State(kind, nodes, hits));
    if (state.row != 0 && target.row != 0) {
      table[state.row + ch] = hits == null ? target.row : -target.row;
    }
    return target;
  }

  // A full cache only limits reuse. Continue with the exact subset and rejoin cached states
  // when possible. Never retain links to an uncached state.
  private State intern(final State key) {
    final State existing = states.get(key);
    if (existing != null) return existing;
    final int cost = key.nodes.length + (key.matches == null ? 0 : key.matches.length);
    final int index = states.size() + 2;
    if (index < MAX_STATES && cost <= MAX_ENTRIES - entries) {
      if (index == rows.length) {
        rows = Arrays.copyOf(rows, index * 2);
        table = Arrays.copyOf(table, rows.length * STRIDE);
      }
      rows[index] = key;
      key.row = index * STRIDE;
      entries += cost;
      states.put(key, key);
    }
    return key;
  }

  private void visit(final Position p) {
    if (!p.visited) {
      p.visited = true;
      work.add(p);
    }
  }

  private void reach(final Position p) {
    if (!p.reached) {
      p.reached = true;
      reached.add(p);
    }
  }

  private void expand(final int previous, final boolean boundary, final int ch) {
    for (int i = 0; i < work.size(); i++) {
      final Position p = work.get(i);
      if (p.node.isTerminal()) matches.addAll(ids.get(p.node.getRegexp()));
      if (ch != END) {
        final NDFANode dest = p.node.getNextNDFA((char) ch);
        if (dest != null) reach(position(dest));
      }
      for (final NDFANode edge : p.epsilon) visit(position(edge));
      for (final AssertionEdge edge : p.tests) {
        if (allows(edge, previous, boundary, ch)) visit(position(edge.destination()));
      }
    }
    for (final Position p : work) p.visited = false;
    work.clear();
  }

  private static boolean allows(
      final AssertionEdge edge, final int previous, final boolean boundary, final int ch) {
    return switch (edge.assertion()) {
      case LINE_START -> previous == BEGIN;
      case LINE_END -> ch == END;
      case WORD_BOUNDARY -> boundary;
      case NON_WORD_BOUNDARY -> !boundary;
    };
  }

  private static boolean isWord(final int c) {
    return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
  }

  /**
   * Return null when cached transitions prove a miss. A zero cell needs construction and a negative
   * cell emits IDs. In both cases replay from the original record boundary.
   */
  public BitSet matchUnlessKnownMiss(final String record) {
    int row = initial.row;
    final int[] transitions = table;
    for (int i = 0; i < record.length(); i++) {
      row = transitions[row + checked(record.charAt(i))];
      if (row <= 0) return match(record);
    }
    return transitions[row + END] > 0 ? null : match(record);
  }

  /** Replace a caller-owned result, leaving it intact on invalid input. */
  public void matchInto(final String record, final BitSet destination) {
    int row = initial.row;
    final int[] transitions = table;
    for (int i = 0; i < record.length(); i++) {
      final int next = transitions[row + checked(record.charAt(i))];
      if (next <= 0) {
        finishInto(record, i, row, destination);
        return;
      }
      row = next;
    }
    if (transitions[row + END] > 0) {
      destination.clear();
    } else {
      finishInto(record, record.length(), row, destination);
    }
  }

  // Every earlier transition was cached and emitted nothing. The nonzero row is
  // the complete state before the first unknown or emitting cell, possibly END.
  private void finishInto(
      final String record, final int start, final int startRow, final BitSet destination) {
    // The prefix and the character at start were checked above. Validate the unseen
    // suffix before clearing any bits. Only slow paths need this extra pass.
    for (int i = start; i < record.length() - 1; i++) checked(record.charAt(i + 1));
    // A subclass can override set() or clear() and re-enter the matcher. Defer all
    // its callbacks until the transition walk has finished.
    final boolean direct = destination.getClass() == BitSet.class;
    final BitSet hits = direct ? destination : new BitSet();
    hits.clear();
    State pending = initial;
    int row = startRow;
    int[] transitions = table;
    for (int i = start; i < record.length(); i++) {
      final int ch = record.charAt(i);
      final int offset = transitions[row + ch];
      if (offset > 0) {
        row = offset;
      } else {
        pending = resolve(pending, row, ch, offset, hits);
        row = pending.row;
        transitions = table;
      }
    }
    final int end = transitions[row + END];
    if (end <= 0) resolve(pending, row, END, end, hits);
    if (!direct) {
      destination.clear();
      destination.or(hits);
    }
  }
}
