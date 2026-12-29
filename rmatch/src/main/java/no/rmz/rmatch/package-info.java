// SPDX-License-Identifier: Apache-2.0
/**
 * Compile many regular expressions into one reusable non-backtracking matcher and search many
 * inputs in pure Java. Choose the API according to the output you need; note that the two APIs
 * accept different regular-expression grammars. Both examples use try-with-resources and can throw
 * {@link no.rmz.rmatch.RegexpParserException} during registration.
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
 * the end excluded. The span grammar supports top-level {@code (?i)} or {@link
 * no.rmz.rmatch.PatternFlag#CASE_INSENSITIVE}, character classes (including ASCII POSIX classes),
 * counted repetitions, line anchors and ASCII word boundaries, without captures, lookaround or
 * scoped mid-pattern flags. A partitioned matcher may invoke actions concurrently.
 *
 * <h2>Identify rules in ASCII records</h2>
 *
 * <p>Use {@link no.rmz.rmatch.AsciiRuleSet} when one hit per rule per record is enough. Each bit
 * corresponds to a zero-based list index. Its separate ASCII record-presence grammar also accepts
 * scoped case flags such as {@code (?i:error)}, named groups and lazy quantifiers, and {@link
 * no.rmz.rmatch.AsciiRuleSet#compileSupported(java.util.List)} can skip unsupported rules while
 * preserving original rule IDs. This example reuses one result across two independent records.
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
