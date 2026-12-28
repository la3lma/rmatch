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
package no.rmz.rmatch;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import no.rmz.rmatch.compiler.RecordRuleCompiler;
import no.rmz.rmatch.impls.RecordAutomaton;

/**
 * Detect which expressions occur in an ASCII record without line feeds. A rule ID is its zero-based
 * position in the input list. Duplicate rules keep separate IDs.
 *
 * <p>This opt-in profile supports scoped ASCII case flags, named groups and lazy quantifiers for
 * presence only. It returns neither captures nor ordered spans. Every accepted branch must require
 * at least one character. The ordinary {@link Matcher} syntax is unchanged.
 *
 * <p>Reuse the set across records. Calls on one set are serialized. Close it when finished.
 */
public final class AsciiRuleSet implements AutoCloseable {
  private RecordAutomaton matcher;
  private final Map<Integer, String> disabled;

  /** Compile all rules, throwing {@link RegexpParserException} on the first unsupported one. */
  public static AsciiRuleSet compile(final List<String> rules) throws RegexpParserException {
    return new AsciiRuleSet(rules, false);
  }

  /**
   * Skip unsupported source expressions and report their original indices in {@link
   * #disabledRules()}. Failure to register a translated expression still aborts compilation.
   */
  public static AsciiRuleSet compileSupported(final List<String> rules)
      throws RegexpParserException {
    return new AsciiRuleSet(rules, true);
  }

  private AsciiRuleSet(final List<String> rules, final boolean lenient)
      throws RegexpParserException {
    final Map<Integer, String> skipped = new HashMap<>();
    final Map<String, List<Integer>> patterns = new HashMap<>();
    int index = 0;
    for (String rule : rules) {
      final int id = index++;
      final String pattern;
      try {
        pattern = RecordRuleCompiler.translate(rule);
      } catch (RegexpParserException ex) {
        if (!lenient) throw new RegexpParserException("Rule " + id + ": " + ex.getMessage());
        skipped.put(id, ex.getMessage());
        continue;
      }
      patterns.computeIfAbsent(pattern, key -> new ArrayList<>()).add(id);
    }
    disabled = Map.copyOf(skipped);
    matcher = new RecordAutomaton(patterns);
  }

  /** Return immutable diagnostics keyed by original input index. */
  public Map<Integer, String> disabledRules() {
    return disabled;
  }

  /**
   * Return an independent bit set with a bit for each rule found anywhere in this record.
   *
   * @throws IllegalArgumentException for non-ASCII input or a line feed
   * @throws IllegalStateException after close
   */
  public synchronized BitSet matchingRules(final String record) {
    if (matcher == null) throw new IllegalStateException("Rule set is closed");
    Objects.requireNonNull(record);
    return matcher.match(record);
  }

  @Override
  public synchronized void close() {
    matcher = null;
  }

  /** One matching record and rule, both indexed from zero. */
  public record RuleHit(int recordIndex, int ruleId) {}

  /**
   * Find the distinct rules present in each independent ASCII record.
   *
   * <p>Returns an immutable list ordered by record index, then rule ID. The same rule appears at
   * most once per record. Identical expressions with different IDs retain each ID. The array is
   * read during the call only. Do not modify it concurrently. A batch holds the same lock as a
   * single-record call, so use bounded batches when sharing a set.
   *
   * @throws NullPointerException if the array or any record is null
   * @throws IllegalArgumentException for non-ASCII input or a line feed
   * @throws IllegalStateException after close
   */
  public synchronized List<RuleHit> matchingPairs(final String[] records) {
    if (matcher == null) throw new IllegalStateException("Rule set is closed");
    final List<RuleHit> pairs = new ArrayList<>();
    for (int i = 0; i < records.length; i++) {
      final BitSet hits = matcher.matchUnlessKnownMiss(records[i]);
      if (hits == null) continue;
      for (int id = hits.nextSetBit(0); id >= 0; id = hits.nextSetBit(id + 1)) {
        pairs.add(new RuleHit(i, id));
      }
    }
    return List.copyOf(pairs);
  }

  /**
   * Replace the contents of {@code destination} with the rules found in one ASCII record.
   *
   * <p>Reuse the same bit set across calls when only the current answer is needed. A miss clears
   * all its bits. The rule set does not retain it. Do not access it concurrently. If the record is
   * invalid, the destination is unchanged.
   *
   * @throws NullPointerException if either argument is null
   * @throws IllegalArgumentException for non-ASCII input or a line feed
   * @throws IllegalStateException after close
   */
  public synchronized void matchingRulesInto(final String record, final BitSet destination) {
    if (matcher == null) throw new IllegalStateException("Rule set is closed");
    Objects.requireNonNull(record);
    Objects.requireNonNull(destination);
    matcher.matchInto(record, destination);
  }
}
