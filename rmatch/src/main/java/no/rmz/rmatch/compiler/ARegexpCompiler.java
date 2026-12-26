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
package no.rmz.rmatch.compiler;

import static no.rmz.rmatch.internal.Checks.checkNotNull;
import static no.rmz.rmatch.internal.Checks.checkState;

import java.util.ArrayDeque;
import java.util.Deque;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.interfaces.NDFANode;
import no.rmz.rmatch.interfaces.Regexp;
import no.rmz.rmatch.interfaces.ZeroWidthAssertion;

/**
 * Builder/compiler that turns parsed regular-expression events into an NDFA fragment.
 *
 * <p>{@link SurfaceRegexpParser} calls the methods from {@link AbstractRegexBuilder}; this class
 * keeps the partially built fragments on a stack and finally exposes the NDFA entry node through
 * {@link #getResult()}.
 */
final class ARegexpCompiler implements AbstractRegexBuilder {

  /**
   * A stack of alternatives builders: the bottom element builds the whole expression, and each open
   * group pushes a fresh builder for its subexpression. All parsed elements go to the innermost
   * (top) builder.
   */
  private final Deque<AlternativesBuilder> builders = new ArrayDeque<>();

  /** The top of the builder stack: the builder for the innermost open scope. */
  final AlternativesBuilder alternativesBuilder() {
    return builders.peek();
  }

  /** Terminal node attached after the final compiled fragment. */
  private final TerminalNode terminal;

  /** The regexp we're compiling. */
  private final Regexp regexp;

  /**
   * When building a character set, we use this builder instance to do it for us. A new instance for
   * each char set.
   */
  private CharSetBuilder charSetStringBuilder;

  /**
   * Create a compiler for one regular expression.
   *
   * @param regexp expression state being compiled
   */
  public ARegexpCompiler(final Regexp regexp) {
    this(regexp, false);
  }

  private final boolean shareRepeatExits;

  ARegexpCompiler(final Regexp regexp, final boolean shareRepeatExits) {
    this.shareRepeatExits = shareRepeatExits;
    this.regexp = checkNotNull(regexp);
    this.terminal = new TerminalNode(regexp);
    builders.push(new AlternativesBuilder(regexp));
  }

  /**
   * Finish compilation and return the NDFA entry node.
   *
   * <p>Call this after the parser has reported the entire pattern. The compiler expects all groups
   * to be balanced at that point.
   *
   * @return NDFA entry node for the compiled expression
   */
  public NDFANode getResult() {
    checkState(builders.size() == 1, "Unbalanced group: missing ')' or ')' without '('");
    final CompiledFragment result = alternativesBuilder().build();
    result.getEndingNode().addEpsilonEdge(terminal);
    return result.getArrivalNode();
  }

  @Override
  public void addString(final String str) {
    final CompiledFragment result = new CompiledFragment(regexp);
    final NDFANode arrival = result.getArrivalNode();

    // Produce a chain of nodes linked by the next character.
    // build the chain backwards from the last char in the string
    // back to the first chracter in the string.
    NDFANode nextNode = result.getEndingNode();
    for (int i = str.length() - 1; i >= 0; i--) {
      final Character myChar = str.charAt(i);
      nextNode = new CharNode(nextNode, myChar, regexp);
    }

    // Finally hook the  arrival node of the result up to
    // the first node in the chain representing the string.
    arrival.addEpsilonEdge(nextNode);

    // If there are no alternatives accumulated so far, or we've just
    // seen a newAlternative been set, start a new alternative,
    // otherwise we append the NDFA representing
    // the string to the end of the last node in the current set of
    // alternatives.
    alternativesBuilder().addLast(result);
  }

  @Override
  public void separateAlternatives() {
    alternativesBuilder().separateAlternatives();
  }

  @Override
  public void startCharSet() {
    charSetStringBuilder = new CharSetBuilder(regexp);
  }

  @Override
  public void endCharSet() {
    final CompiledFragment result = charSetStringBuilder.build();
    alternativesBuilder().addLast(result);
  }

  @Override
  public void invertCharSet() {
    charSetStringBuilder.invert();
  }

  @Override
  public void addToCharSet(final String cs) {
    charSetStringBuilder.addChars(cs);
  }

  @Override
  public void addRangeToCharSet(final char startOfRange, final char endOfRange) {
    charSetStringBuilder.addRange(startOfRange, endOfRange);
  }

  @Override
  public void addAnyChar() {
    final CompiledFragment fragment = new CompiledFragment(regexp);
    final NDFANode resultNode = new AnyCharNode(fragment.getEndingNode(), regexp);
    fragment.getArrivalNode().addEpsilonEdge(resultNode);
    alternativesBuilder().addLast(fragment);
  }

  @Override
  public void addBeginningOfLine() {
    addAssertion(ZeroWidthAssertion.LINE_START);
  }

  @Override
  public void addEndOfLine() {
    addAssertion(ZeroWidthAssertion.LINE_END);
  }

  @Override
  public void addWordBoundary() {
    addAssertion(ZeroWidthAssertion.WORD_BOUNDARY);
  }

  @Override
  public void addNonWordBoundary() {
    addAssertion(ZeroWidthAssertion.NON_WORD_BOUNDARY);
  }

  private void addAssertion(final ZeroWidthAssertion assertion) {
    regexp.markUsesContextAssertions();
    final CompiledFragment fragment = new CompiledFragment(regexp);
    fragment.getArrivalNode().addAssertionEdge(assertion, fragment.getEndingNode());
    alternativesBuilder().addLast(fragment);
  }

  @Override
  public void addOptionalSingular() {
    final CompiledFragment last = alternativesBuilder().getLastFragment();
    last.getArrivalNode().addEpsilonEdge(last.getEndingNode());
  }

  @Override
  public void addOptionalCopies(final int count, final Atom atom) throws RegexpParserException {
    if (!shareRepeatExits) {
      AbstractRegexBuilder.super.addOptionalCopies(count, atom);
      return;
    }
    // Stopping after k copies is equivalent to skipping every remaining copy. Sharing
    // that exit keeps a miss from traversing the starts of all the later copies.
    final NDFANode[] starts = new NDFANode[count];
    starts[0] = alternativesBuilder().getLastFragment().getArrivalNode();
    for (int i = 1; i < count; i++) {
      atom.emit();
      starts[i] = alternativesBuilder().getLastFragment().getArrivalNode();
    }
    final NDFANode exit = alternativesBuilder().getLastFragment().getEndingNode();
    for (final NDFANode start : starts) {
      start.addEpsilonEdge(exit);
    }
  }

  @Override
  public void addOptionalZeroOrMulti() {
    final CompiledFragment last = alternativesBuilder().getLastFragment();
    last.getArrivalNode().addEpsilonEdge(last.getEndingNode());
    last.getEndingNode().addEpsilonEdge(last.getArrivalNode());
  }

  @Override
  public void addOptionalOnceOrMulti() {
    final CompiledFragment last = alternativesBuilder().getLastFragment();
    last.getEndingNode().addEpsilonEdge(last.getArrivalNode());
  }

  @Override
  public void startGroup() {
    builders.push(new AlternativesBuilder(regexp));
  }

  @Override
  public void endGroup() {
    checkState(builders.size() > 1, "')' without matching '('");
    final CompiledFragment group = builders.pop().build();
    // The finished group becomes a single quantifiable atom in the enclosing scope.
    alternativesBuilder().addLast(group);
  }
}
