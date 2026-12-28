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

import java.util.*;
import no.rmz.rmatch.interfaces.NDFANode;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.utils.RegexStringBuffer;

/**
 * Skip to literal prefixes of a small set of expressions, then continue in the state reached by
 * each prefix. Only used for built-in, assertion-free graphs on string buffers.
 */
public final class PrefixSearch {
  private static final int ASCII = 128;
  private static final int MAX_RULES = 16;
  private static final int MAX_PREFIXES = 32;
  private static final int MAX_PREFIX_LENGTH = 16;
  private static final int MAX_BRANCHES = 6;
  private static final int MAX_STATES_PER_RULE = 128;
  private static final int MAX_NODE_VISITS = 8192;
  private static final int STRIDE = 32;
  private final Entry[] buckets = new Entry[ASCII * STRIDE];
  private int count;

  private PrefixSearch() {}

  /** Return null when any rule needs the general matcher. */
  public static PrefixSearch compile(final Collection<Regexp> rules) {
    if (rules.size() < 2 || rules.size() > MAX_RULES) {
      return null;
    }
    final PrefixSearch search = new PrefixSearch();
    try {
      for (final Regexp rule : rules) {
        if (!rule.isCompiled() || rule.usesContextAssertions()) {
          return null;
        }
        final Planner planner = new Planner();
        final State start = planner.build(Set.of(rule.getMyNode()));
        search.collect(rule, start, "", planner.repeating);
      }
    } catch (UnsupportedOperationException unsupported) {
      return null;
    }
    return search;
  }

  // Stop at the first acceptance, loop or broad character class on each path. This
  // yields a prefix-free cover per rule, even for nested or duplicate alternatives.
  private void collect(
      final Regexp rule, final State state, final String prefix, final BitSet repeating) {
    if (count >= MAX_PREFIXES || state.width == 0 && !state.terminal) {
      throw new UnsupportedOperationException();
    }
    if (state.terminal
        || state.loop
        || state.width > MAX_BRANCHES
        || prefix.length() == MAX_PREFIX_LENGTH) {
      if (prefix.isEmpty() || repeating.get(prefix.charAt(prefix.length() - 1))) {
        throw new UnsupportedOperationException();
      }
      // One-unit prefixes can precede any second unit, including EOF.
      final int key = bucket(prefix, 0);
      final int copies = prefix.length() == 1 ? STRIDE : 1;
      for (int i = key; i < key + copies; i++) {
        buckets[i] = new Entry(rule, prefix, state, buckets[i]);
      }
      count++;
      return;
    }
    for (char ch = 0; ch < ASCII; ch++) {
      if (state.next[ch] != null) {
        collect(rule, state.next[ch], prefix + ch, repeating);
      }
    }
  }

  /** Report the last accepting end for every rule and overlapping start. */
  public void scan(final RegexStringBuffer input) {
    final String text = input.getString(0, input.getLength());
    for (int start = 0; start < text.length(); start++) {
      for (Entry entry = buckets[bucket(text, start)]; entry != null; entry = entry.next) {
        if (text.startsWith(entry.prefix, start)) {
          entry.check(input, text, start);
        }
      }
    }
  }

  // A pair selects a short list. Check the entire prefix, including both
  // units, before entering its continuation, so collisions are harmless.
  private static int bucket(final String text, final int start) {
    final int first = text.charAt(start) & (ASCII - 1);
    final int second = start + 1 < text.length() ? text.charAt(start + 1) : 0;
    return first * STRIDE + (second & (STRIDE - 1));
  }

  private record Entry(Regexp rule, String prefix, State resume, Entry next) {
    void check(final RegexStringBuffer input, final String text, final int start) {
      final int end = resume.longestEnd(text, start + prefix.length());
      if (end >= 0) {
        rule.performActions(input, start, end - 1);
      }
    }
  }

  private static final class State {
    private final State[] next = new State[ASCII];
    private boolean terminal;
    private boolean building = true;
    private boolean loop;
    private int width;

    private int longestEnd(final String text, final int from) {
      State current = this;
      int end = terminal ? from : -1;
      for (int pos = from; pos < text.length(); pos++) {
        final char ch = text.charAt(pos);
        current = ch < ASCII ? current.next[ch] : null;
        if (current == null) {
          break;
        }
        if (current.terminal) {
          end = pos + 1;
        }
      }
      return end;
    }
  }

  /** Bounded subset construction. Only the states reachable from a prefix survive compilation. */
  private static final class Planner {
    private final Map<Set<NDFANode>, State> states = new HashMap<>();
    private final BitSet repeating = new BitSet(ASCII);
    private int budget = MAX_NODE_VISITS;

    // Adjacent characters of a class often have exactly the same destination.
    // The planner is local to one rule. Never retain its mutable target set.
    private NDFANode recentSeed;
    private State recentState;
    private int recentVisits;

    private State build(final Set<NDFANode> seeds) {
      final NDFANode only = seeds.size() == 1 ? seeds.iterator().next() : null;
      // Every epsilon target belongs to this closure, so each outgoing set has
      // at most recentVisits members. Leave that much budget after charging the
      // visits. Near the limit replay the original per-node checks instead.
      if (only != null && only == recentSeed && budget >= 2 * recentVisits) {
        budget -= recentVisits;
        return recentState;
      }
      final int before = budget;
      final Set<NDFANode> active = closure(seeds);
      final int visits = before - budget;
      final State state = expand(active);
      if (only != null) {
        recentSeed = only;
        recentState = state;
        recentVisits = visits;
      }
      return state;
    }

    private State expand(final Set<NDFANode> active) {
      final State known = states.get(active);
      if (known != null) {
        return known;
      }
      if (states.size() >= MAX_STATES_PER_RULE) {
        throw new UnsupportedOperationException();
      }
      final State state = new State();
      states.put(active, state);
      state.terminal = active.stream().anyMatch(NDFANode::isTerminal);
      final Set<NDFANode> targets = new HashSet<>();
      for (char ch = 0; ch < ASCII; ch++) {
        targets.clear();
        for (final NDFANode source : active) {
          final NDFANode dest = source.getNextNDFA(ch);
          if (dest != null) {
            targets.add(dest);
          }
        }
        if (!targets.isEmpty()) {
          link(state, ch, build(targets));
        }
      }
      state.building = false;
      return state;
    }

    // Only self-loops may consume an unbounded run. A prefix must end outside
    // every such run so repeated candidate starts cannot rescan a long suffix.
    private void link(final State source, final char ch, final State target) {
      if (source == target) {
        repeating.set(ch);
        source.loop = true;
      } else if (target.building) {
        throw new UnsupportedOperationException();
      }
      source.next[ch] = target;
      source.width++;
    }

    private Set<NDFANode> closure(final Set<NDFANode> seeds) {
      final Set<NDFANode> visited = new HashSet<>(seeds);
      final Deque<NDFANode> pending = new ArrayDeque<>(seeds);
      final Set<NDFANode> active = new HashSet<>();
      while (!pending.isEmpty()) {
        final NDFANode node = pending.removeFirst();
        if (--budget < 0 || !node.getAssertionEdges().isEmpty()) {
          throw new UnsupportedOperationException();
        }
        if (!(node instanceof PaddingNDFANode)) {
          if (!supported(node)) {
            throw new UnsupportedOperationException();
          }
          active.add(node);
        }
        final var edges = node.getEpsilons();
        if (edges.size() > budget) {
          throw new UnsupportedOperationException();
        }
        for (final NDFANode edge : edges) {
          if (visited.add(edge)) {
            pending.add(edge);
          }
        }
      }
      return active;
    }

    private static boolean supported(final NDFANode node) {
      return node instanceof TerminalNode
          || node instanceof CharNode literal && literal.isAscii()
          || node instanceof CharRangeNode range && range.isAscii();
    }
  }
}
