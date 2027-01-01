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

import java.util.IdentityHashMap;
import java.util.Set;
import no.rmz.rmatch.interfaces.DFANode;
import no.rmz.rmatch.interfaces.MatchContext;
import no.rmz.rmatch.interfaces.MatchSet;
import no.rmz.rmatch.interfaces.NodeStorage;
import no.rmz.rmatch.interfaces.RunnableMatchesHolder;

/**
 * Starts that have never accepted any rule. The standard compiler gives each expression its own
 * graph. Wide assertion starts admit the entire first node, and advancing it can only lose
 * expressions. At a given position all starts at the same node therefore share exactly the same
 * remaining candidates and context.
 *
 * <p>Splice only actual offsets. At the first acceptance, transfer every member to ordinary
 * per-start bookkeeping for the rest of its lifetime.
 */
final class PendingStarts {
  private static final class Start {
    int offset;
    Start next;
    // Only a chain head owns these fields.
    Start tail;
    Start sibling;
    DFANode state;
  }

  private static final class Frontier {
    final IdentityHashMap<DFANode, Start> index = new IdentityHashMap<>(8);
    Start groups;

    void add(DFANode state, Start chain) {
      Start group = index.get(state);
      if (group == null) {
        index.put(state, chain);
        chain.state = state;
        chain.sibling = groups;
        groups = chain;
      } else {
        group.tail.next = chain;
        group.tail = chain.tail;
      }
    }
  }

  private Frontier current = new Frontier();
  private Frontier next = new Frontier();
  private Start free;

  void start(DFANode state, int pos, MatchContext context, Set<MatchSet> active) {
    if (terminal(state) || state.failsSomeRegexps()) {
      active.add(MatchSetImpl.firstAcceptance(pos, state, pos, context));
      return;
    }
    Start cell = free;
    if (cell == null) {
      cell = new Start();
    } else {
      free = cell.next;
      cell.next = null;
    }
    cell.offset = pos;
    cell.tail = cell;
    current.add(state, cell);
  }

  private static boolean terminal(DFANode state) {
    return !((DFANodeImpl) state).getTerminalRegexpsCached().isEmpty();
  }

  void advance(
      NodeStorage storage,
      Character ch,
      int pos,
      MatchContext context,
      Set<MatchSet> active,
      RunnableMatchesHolder ready) {
    while (current.groups != null) {
      Start head = current.groups;
      current.groups = head.sibling;
      current.index.remove(head.state);
      DFANode dest = head.state.getNext(ch, storage, context);
      if (dest != null) {
        if (dest.failsSomeRegexps()) {
          // A failure can exclude even a rule that never accepted. Expand from
          // the old nonterminal node and let ordinary progress handle this edge.
          for (Start s = head; s != null; s = s.next) {
            MatchSet set = MatchSetImpl.firstAcceptance(s.offset, head.state, pos - 1, context);
            set.progress(storage, ch, pos, ready, context);
            if (set.hasMatches()) {
              active.add(set);
            }
          }
        } else if (terminal(dest)) {
          for (Start s = head; s != null; s = s.next) {
            active.add(MatchSetImpl.firstAcceptance(s.offset, dest, pos, context));
          }
        } else {
          next.add(dest, head);
          continue;
        }
      }
      head.tail.next = free;
      free = head;
    }
    Frontier old = current;
    current = next;
    next = old;
  }
}
