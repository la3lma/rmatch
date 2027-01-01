/**
 * Copyright 2012. Bjørn Remseth (rmz@rmz.no).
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

import static no.rmz.rmatch.internal.Checks.checkArgument;
import static no.rmz.rmatch.internal.Checks.checkNotNull;
import static no.rmz.rmatch.internal.Checks.checkState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.interfaces.*;

/** Representation of a parsed regular expression. */
public final class RegexpImpl implements Regexp {

  /** The Regexp string represented by this Regexp. */
  private final String rexpString;

  /**
   * Actions associated with this regular expression. Identity checks make repeated registration of
   * the same callback instance idempotent without imposing hash-table overhead on the match path.
   */
  private final List<Action> actions = new ArrayList<>(1);

  /**
   * The set of nodes that are currently involved in matching expressions for this regular
   * expression.
   */
  private final Set<Node> activeNodes = new HashSet<>();

  /** The set of nodes that permit successful termination of matches for this regular expression. */
  private final Set<Node> terminatingNodes = new HashSet<>();

  /**
   * MatchSetImpl creates at most one match per expression and set. Its end can change, so keep the
   * match itself. Overlapping starts belong to different sets and may all be pending at once.
   */
  private final ConcurrentHashMap<MatchSet, Match> pending = new ConcurrentHashMap<>();

  /** The starting node in the NDFA that represents this regular expression. */
  private NDFANode myNode;

  /** Cache for first-character matching results to optimize O(l*m) bottleneck. */
  private final Map<Character, Boolean> firstCharacterCache = new HashMap<>();

  /** Number of characters covered by the ASCII fast-path cache. */
  private static final int ASCII_LIMIT = 128;

  /** ASCII first-character cache: 0 = unknown, 1 = can start, 2 = cannot start. */
  private final byte[] asciiFirstCharCache = new byte[ASCII_LIMIT];

  /** True when this regexp contains zero-width assertions that need input context. */
  private boolean usesContextAssertions = false;

  /**
   * Make a new instance of Regexp representing a regular expression.
   *
   * @param rexpString a string representation of the regular expression.
   */
  public RegexpImpl(final String rexpString) {
    checkNotNull(rexpString, "regexpString can't be null");
    this.rexpString = rexpString;
  }

  @Override
  public boolean isCompiled() {
    return (myNode != null);
  }

  @Override
  public void setMyNDFANode(final NDFANode myNode) {
    assert (!isCompiled());
    this.myNode = myNode;
  }

  @Override
  public NDFANode getMyNode() {
    return myNode;
  }

  @Override
  public boolean isActiveFor(final Node n) {
    checkNotNull(n);
    return activeNodes.contains(n);
  }

  @Override
  public void addActive(final Node n) {
    checkNotNull(n);
    activeNodes.add(n);
  }

  @Override
  public void addTerminalNode(final Node n) {
    checkNotNull(n);
    terminatingNodes.add(n);
  }

  @Override
  public boolean hasTerminalNdfaNode(final Node n) {
    checkNotNull(n);
    return terminatingNodes.contains(n);
  }

  @Override
  public String getRexpString() {
    return rexpString;
  }

  @Override
  public void add(final Action a) {
    checkNotNull(a);
    for (final Action registered : actions) {
      if (registered == a) {
        return;
      }
    }
    actions.add(a);
  }

  /** A dictionary may cache this callback only after registration has been frozen. */
  Action soleAction() {
    return actions.size() == 1 ? actions.get(0) : null;
  }

  @Override
  public void performActions(final Buffer b, final int start, final int end) {
    // Engines track matches with inclusive end offsets; the public Action
    // contract is half-open [start, end), so convert before dispatch.
    for (final Action a : actions) {
      a.performMatch(b, start, end + 1);
    }
  }

  @Override
  public void abandonMatchSet(final MatchSet ms) {
    pending.remove(ms);
  }

  @Override
  public void registerMatch(final Match m) {
    checkNotNull(m);
    final Match previous = pending.putIfAbsent(m.getMatchSet(), m);
    checkState(previous == null, "Match already registered for this expression and match set");
  }

  /**
   * True iff m can never become dominating.
   *
   * @param m the node that may or may not dominate this strongy.
   * @return true iff this node is strongly dominated by m
   */
  @Override
  public boolean isStronglyDominated(final Match m) {
    return false; // XXX Possible future optimization
  }

  @Override
  public boolean isDominating(final Match m) {
    return m.getRegexp() == this && hasMatch(m);
  }

  @Override
  public void abandonMatch(final Match m, final Character currentChar) {
    checkNotNull(m);
    checkArgument(this == m.getRegexp());
    final boolean removed = pending.remove(m.getMatchSet(), m);
    checkArgument(removed);
  }

  @Override
  public void commitUndominated(final RunnableMatchesHolder runnableMatches) {
    if (pending.isEmpty()) {
      return;
    }

    // A request from one set commits all final candidates for this expression.
    for (final Match match : pending.values()) {
      if (match.isFinal()) {
        runnableMatches.add(match);
      }
    }
    pending.clear();
  }

  @Override
  public String toString() {
    return "RegexpImpl{string = '" + rexpString + "', actions = " + actions + "}";
  }

  @Override
  public int compareTo(final Regexp other) {
    checkNotNull(other);
    return this.getRexpString().compareTo(other.getRexpString());
  }

  @Override
  public boolean equals(final Object o) {
    if (o instanceof RegexpImpl) {
      return compareTo((Regexp) o) == 0;
    } else {
      return false;
    }
  }

  @Override
  public int hashCode() {
    return this.rexpString.hashCode();
  }

  @Override
  public boolean hasMatch(final Match m) {
    checkNotNull(m);
    return pending.get(m.getMatchSet()) == m;
  }

  @Override
  public boolean hasMatches() {
    return !pending.isEmpty();
  }

  @Override
  public boolean canStartWith(final Character ch) {
    final char c = ch;
    if (c < ASCII_LIMIT) {
      // Lock-free fast path: recomputation on a racy miss is benign and idempotent.
      final byte cached = asciiFirstCharCache[c];
      if (cached != 0) {
        return cached == 1;
      }
      final boolean result = computeCanStartWith(ch);
      asciiFirstCharCache[c] = result ? (byte) 1 : (byte) 2;
      return result;
    }
    return canStartWithNonAscii(ch);
  }

  @Override
  public boolean canStartWith(final Character ch, final MatchContext context) {
    if (!usesContextAssertions) {
      return canStartWith(ch);
    }
    if (myNode == null) {
      return false;
    }
    return !myNode.getNextSet(ch, context).isEmpty();
  }

  @Override
  public void markUsesContextAssertions() {
    usesContextAssertions = true;
    firstCharacterCache.clear();
    Arrays.fill(asciiFirstCharCache, (byte) 0);
  }

  @Override
  public boolean usesContextAssertions() {
    return usesContextAssertions;
  }

  private synchronized boolean canStartWithNonAscii(final Character ch) {
    // Return cached result if available
    Boolean cachedResult = firstCharacterCache.get(ch);
    if (cachedResult != null) {
      return cachedResult;
    }

    // Compute and cache the result
    boolean result = computeCanStartWith(ch);
    firstCharacterCache.put(ch, result);
    return result;
  }

  /**
   * Compute whether this regexp can start with the given character by examining the NDFA starting
   * from the root node, considering epsilon transitions.
   *
   * @param ch the character to check
   * @return true if the regexp can start with the given character
   */
  private boolean computeCanStartWith(final Character ch) {
    if (myNode == null) {
      return false; // Not compiled yet
    }

    // Use the NDFA's getNextSet method to see if there are any valid next states
    // from the starting node when consuming this character
    final Set<NDFANode> nextStates = myNode.getNextSet(ch);
    return !nextStates.isEmpty();
  }
}
