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

  /** Scan a validated record, resolving trailing assertions at a final non-consuming sentinel. */
  public BitSet match(final String record) {
    final BitSet hits = new BitSet();
    State uncached = initial;
    int row = initial.row;
    for (int i = 0; i <= record.length(); i++) {
      final int ch = i == record.length() ? END : record.charAt(i);
      final int offset = row == 0 ? 0 : table[row + ch];
      if (offset > 0) {
        row = offset;
        continue;
      }
      final State next;
      if (offset < 0) {
        next = rows[-offset / STRIDE];
      } else {
        next = advance(row == 0 ? uncached : rows[row / STRIDE], ch);
      }
      if (next.matches != null) {
        for (final int id : next.matches) hits.set(id);
      }
      row = next.row;
      if (row == 0) uncached = next;
    }
    return hits;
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
}
