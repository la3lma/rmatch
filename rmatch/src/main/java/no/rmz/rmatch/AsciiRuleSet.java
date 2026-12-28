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
 * Identify which rules occur in each ASCII record. A rule ID is its zero-based position in the
 * source list. Duplicate expressions retain separate IDs. Each rule contributes at most one hit per
 * record, regardless of how many times it matches. Use {@link Matcher} for match positions.
 *
 * <p>The caller supplies record boundaries. A record may be empty and may contain carriage returns.
 * Line feeds and characters above U+007F are rejected, even when no rules are active. Anchors
 * {@code ^} and {@code $} apply to the entire record. Matches never cross record boundaries.
 *
 * <p>Rules must be ASCII and must consume at least one character on every successful path. The
 * record grammar accepts scoped flags such as {@code (?i:error)}, named groups and lazy
 * quantifiers. Case folding is ASCII. Group names produce no captures. Lookaround and
 * backreferences are unsupported.
 *
 * <p>Compile once, reuse for multiple searches and close with try-with-resources. Searches and
 * {@link #close()} on the same instance are serialized. Callers sharing a set must still manage
 * access to their own input arrays and result objects.
 *
 * @see #matchingRules(String)
 * @see #matchingRulesInto(String, BitSet)
 * @see #matchingPairs(String[])
 * @see <a href="https://la3lma.github.io/rmatch-performance-measurements/gitleaks.html">Record
 *     benchmark and methodology</a>
 */
public final class AsciiRuleSet implements AutoCloseable {
  private RecordAutomaton matcher;
  private final Map<Integer, String> disabled;

  /**
   * Compile every rule. An empty list is valid and produces no hits.
   *
   * @param rules expressions in rule ID order, read during compilation only
   * @return a new rule set ready to search records
   * @throws RegexpParserException if a rule is unsupported or compilation fails
   * @throws NullPointerException if the list or an element is null
   */
  public static AsciiRuleSet compile(final List<String> rules) throws RegexpParserException {
    return new AsciiRuleSet(rules, false);
  }

  /**
   * Compile the supported rules while preserving their original IDs.
   *
   * <p>Inspect {@link #disabledRules()} before relying on the results. If the second of three
   * expressions is rejected, the active rules retain IDs 0 and 2. A failure while registering a
   * translated expression still aborts compilation.
   *
   * @param rules expressions in rule ID order, read during compilation only
   * @return a new rule set with diagnostics for every skipped expression
   * @throws RegexpParserException if compilation of a translated rule fails
   * @throws NullPointerException if the list or an element is null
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

  /**
   * Inspect the expressions skipped by {@link #compileSupported(List)}. Diagnostics remain
   * available after closing the set.
   *
   * @return an immutable map from original rule IDs to rejection reasons, empty if all rules
   *     compiled
   */
  public Map<Integer, String> disabledRules() {
    return disabled;
  }

  /**
   * Find all rules present anywhere in one record. The caller can retain or modify the returned bit
   * set independently of later searches.
   *
   * @param record complete ASCII record without a line feed
   * @return a fresh mutable bit set containing the matching rule IDs
   * @throws NullPointerException if the record is null
   * @throws IllegalArgumentException for non-ASCII input or a line feed
   * @throws IllegalStateException after close
   */
  public synchronized BitSet matchingRules(final String record) {
    if (matcher == null) throw new IllegalStateException("Rule set is closed");
    Objects.requireNonNull(record);
    return matcher.match(record);
  }

  /**
   * Release the compiled matcher and its transition cache. Closing again has no effect. Searches on
   * a closed set throw {@link IllegalStateException}. Previously returned results remain valid.
   */
  @Override
  public synchronized void close() {
    matcher = null;
  }

  /**
   * One result from {@link AsciiRuleSet#matchingPairs(String[])}.
   *
   * @param recordIndex zero-based position in the input array
   * @param ruleId zero-based position in the original rule list
   */
  public record RuleHit(int recordIndex, int ruleId) {}

  /**
   * Find the distinct rules present in each independent ASCII record.
   *
   * <p>Returns an immutable list ordered by record index, then rule ID. The same rule appears at
   * most once per record. Identical expressions with different IDs retain each ID. The array is
   * read during the call only. Do not modify it concurrently. A batch holds the same lock as a
   * single-record call, so use bounded batches when sharing a set.
   *
   * @param records complete ASCII records without line feeds
   * @return an immutable list of matching pairs, empty if no rule matched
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
   * <p>To retain the answer across the next call, clone the bit set or use {@link
   * #matchingRules(String)} instead.
   *
   * @param record complete ASCII record without a line feed
   * @param destination caller-owned bit set to overwrite with the matching rule IDs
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
