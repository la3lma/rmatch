// SPDX-License-Identifier: Apache-2.0
/**
 * Compile a set of expressions once and search many inputs. Choose the API according to the result
 * you need. Both examples use try-with-resources and can throw {@link
 * no.rmz.rmatch.RegexpParserException} during registration.
 *
 * <h2>Report match positions</h2>
 *
 * <p>Use {@link no.rmz.rmatch.RMatch} to create a {@link no.rmz.rmatch.Matcher}. Each expression
 * reports the longest nonempty match at each start position. Starts can overlap. This example
 * prints {@code aaa}, {@code aa} and {@code a} in unspecified order.
 *
 * <pre>{@code
 * try (Matcher matcher = RMatch.newSingleMatcher()) {
 *   matcher.add("a+", (buffer, start, end) ->
 *       System.out.println(buffer.getString(start, end)));
 *   matcher.match(RMatch.stringBuffer("aaa"));
 * }
 * }</pre>
 *
 * <p>Register all expressions before the first scan. String offsets count UTF-16 code units, with
 * the end excluded. A partitioned matcher may invoke actions concurrently.
 *
 * <h2>Identify rules in ASCII records</h2>
 *
 * <p>Use {@link no.rmz.rmatch.AsciiRuleSet} when one hit per rule per record is enough. Each bit
 * corresponds to a zero-based list index. This example uses a scoped case flag from the record
 * grammar and reuses one result across two independent records.
 *
 * <pre>{@code
 * var patterns = java.util.List.of("(?i:error)", "code=[0-9]+");
 * try (AsciiRuleSet rules = AsciiRuleSet.compile(patterns)) {
 *   var hits = new java.util.BitSet();
 *   rules.matchingRulesInto("ERROR code=42", hits); // Bits 0 and 1 are set.
 *   rules.matchingRulesInto("OK", hits);            // All bits are clear.
 * }
 * }</pre>
 *
 * <p>Use {@link no.rmz.rmatch.AsciiRuleSet#matchingRules(String)} to keep independent answers, or
 * {@link no.rmz.rmatch.AsciiRuleSet#matchingPairs(String[])} to receive every matching record and
 * rule ID in a batch. Supply complete records with no line feeds.
 */
package no.rmz.rmatch;
