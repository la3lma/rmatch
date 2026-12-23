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

import java.util.*;
import no.rmz.rmatch.interfaces.*;

/**
 * Compute a context-sensitive transition for an entire DFA basis. The union of individual successor
 * sets equals the closure of the union of their direct destinations. Doing this together avoids
 * retaining a tree (often empty) per NDFA node, character and context.
 *
 * <p>Only used for the built-in compiler after registration freezes. The owning DFA still memoizes
 * the resulting transition. Neither cached closures nor scratch space contain input.
 */
final class WideTransition {
  static final int MIN_WIDTH = 256;
  private final Collection<NDFANode> roots;
  private final NDFANode[][] before = new NDFANode[4][];

  WideTransition(final Collection<NDFANode> roots) {
    this.roots = roots;
  }

  SortedSet<NDFANode> step(final Character ch, final MatchContext context) {
    final SortedSet<NDFANode> reached = new TreeSet<>();
    for (final NDFANode node : sources(context)) {
      final NDFANode next = node.getNextNDFA(ch);
      if (next != null) {
        reached.add(next);
      }
    }
    expand(reached, context, true);
    return reached;
  }

  // Before consumption only LINE_START and the boundary before the current character
  // can vary. After consumption we must evaluate the remaining assertions afresh.
  private synchronized NDFANode[] sources(final MatchContext context) {
    final int key = (context.atLineStart() ? 1 : 0) | (context.atWordBoundaryBefore() ? 2 : 0);
    if (before[key] == null) {
      final Set<NDFANode> nodes = new LinkedHashSet<>(roots);
      expand(nodes, context, false);
      before[key] = nodes.toArray(NDFANode[]::new);
    }
    return before[key];
  }

  private static void expand(
      final Set<NDFANode> nodes, final MatchContext context, final boolean after) {
    final Deque<NDFANode> pending = new ArrayDeque<>(nodes);
    while (!pending.isEmpty()) {
      final NDFANode node = pending.removeFirst();
      for (final NDFANode next : node.getEpsilons()) {
        if (nodes.add(next)) {
          pending.addLast(next);
        }
      }
      for (final AssertionEdge edge : node.getAssertionEdges()) {
        if (edge.isSatisfiedBy(context, after) && nodes.add(edge.destination())) {
          pending.addLast(edge.destination());
        }
      }
    }
  }
}
