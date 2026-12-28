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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import no.rmz.rmatch.compiler.NDFACompilerImpl;
import no.rmz.rmatch.interfaces.Match;
import org.junit.jupiter.api.Test;

final class MatchSetTerminationTest {
  private final NodeStorageImpl nodes = new NodeStorageImpl();
  private final RegexpStorageImpl rules = new RegexpStorageImpl(nodes, new NDFACompilerImpl());
  private final RunnableMatchesHolderImpl ready = new RunnableMatchesHolderImpl();

  @Test
  void progressStagesTheFinishedMatchAndLeavesOnlyActiveSurvivors() throws Exception {
    rules.add("a+", (b, start, end) -> {});
    rules.add("a+b", (b, start, end) -> {});
    final var set = new MatchSetImpl(0, nodes.getNextFromStartNode('a'));
    final Match first = set.getMatches().iterator().next();
    assertSame(rules.getRegexp("a+"), first.getRegexp());
    assertSweepIsIdle(set);

    set.progress(nodes, 'a', 1, ready);
    assertEquals(1, first.getEnd());
    assertFalse(ready.hasMatches());
    assertSweepIsIdle(set);

    // The same step ends a+ and materializes a+b. Progress owns the first result.
    set.progress(nodes, 'b', 2, ready);
    assertEquals(Set.of(first), ready.getMatches());
    final Match second = set.getMatches().iterator().next();
    assertSame(rules.getRegexp("a+b"), second.getRegexp());
    assertEquals(Set.of(second), set.getMatches());
    assertSweepIsIdle(set);

    ready.clear();
    set.progress(nodes, '!', 3, ready);
    assertEquals(Set.of(second), ready.getMatches());
    assertFalse(set.hasMatches());
  }

  private void assertSweepIsIdle(final MatchSetImpl set) {
    final Set<Match> survivors = set.getMatches();
    final Set<Match> queued = Set.copyOf(ready.getMatches());
    assertTrue(set.hasMatches());
    assertFalse(survivors.isEmpty());
    assertTrue(survivors.stream().allMatch(Match::isActive));
    set.finalCommit(ready);
    assertEquals(queued, ready.getMatches());
    assertEquals(survivors, set.getMatches());
  }

  @Test
  void terminatedSetCommitsOnceAndCannotRestart() throws Exception {
    rules.add("a+", (b, start, end) -> {});
    final var set = new MatchSetImpl(0, nodes.getNextFromStartNode('a'));
    final Match match = set.getMatches().iterator().next();
    assertTrue(match.getRegexp().hasMatch(match));

    set.progress(nodes, '!', 1, ready);
    assertEquals(Set.of(match), ready.getMatches());
    assertFalse(match.getRegexp().hasMatches());
    assertTrue(set.getMatches().isEmpty());
    assertFalse(set.hasMatches());

    ready.clear();
    set.progress(nodes, 'a', 2, ready);
    set.finalCommit(ready);
    assertFalse(ready.hasMatches());
    assertFalse(set.hasMatches());
    assertFalse(match.getRegexp().hasMatches());
  }

  @Test
  void liveSetRemembersRemovalWhileAnotherCandidateContinues() throws Exception {
    rules.add("a+", (b, start, end) -> {});
    rules.add("a+b", (b, start, end) -> {});
    final var set = new MatchSetImpl(0, nodes.getNextFromStartNode('a'));
    final Match first = set.getMatches().iterator().next();
    assertSame(rules.getRegexp("a+"), first.getRegexp());
    set.removeMatch(first);

    // The loop is terminal again. Only the unfinished a+b may still produce a match.
    set.progress(nodes, 'a', 1, ready);
    assertFalse(first.getRegexp().hasMatches());
    assertTrue(set.getMatches().isEmpty());
    assertTrue(set.hasMatches());

    set.progress(nodes, 'b', 2, ready);
    set.progress(nodes, '!', 3, ready);
    assertEquals(1, ready.getMatches().size());
    final Match survivor = ready.getMatches().iterator().next();
    assertSame(rules.getRegexp("a+b"), survivor.getRegexp());
    assertEquals(0, survivor.getStart());
    assertEquals(2, survivor.getEnd());
    assertFalse(survivor.getRegexp().hasMatches());
    assertFalse(set.hasMatches());
  }
}
