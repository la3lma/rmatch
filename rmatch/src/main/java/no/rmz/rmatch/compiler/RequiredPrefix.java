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

import no.rmz.rmatch.interfaces.NDFANode;
import no.rmz.rmatch.interfaces.Regexp;

/** A literal prefix proved from the only possible path out of a compiled expression. */
public final class RequiredPrefix {
  private RequiredPrefix() {}

  /**
   * Return a nonempty prefix or null when the prefix is not selective enough to skip input. Stops
   * before any branch, quantifier that can skip a character or unsupported node. A bound on graph
   * traversal also covers cyclic automata and very deeply nested groups.
   */
  public static String find(final Regexp regexp) {
    if (regexp == null || !regexp.isCompiled() || regexp.usesContextAssertions()) {
      return null;
    }
    final String source = regexp.getRexpString();
    if (source.startsWith("(?")) {
      return null;
    }
    final int length = provenLength(regexp.getMyNode(), source);
    return length < 3 ? null : source.substring(0, length);
  }

  private static int provenLength(final NDFANode start, final String source) {
    NDFANode node = start;
    // Test the source text against each exact transition. Escapes and classes can make
    // the source differ from the required text. In that case keep only the proven part.
    int length = 0;
    for (int step = 0; step < 64 && length < Math.min(16, source.length()); step++) {
      if (node == null || node.isTerminal() || !node.getAssertionEdges().isEmpty()) {
        break;
      }
      final var epsilons = node.getEpsilons();
      if (node instanceof PaddingNDFANode && epsilons.size() == 1) {
        node = epsilons.first();
      } else if (node instanceof CharNode && epsilons.isEmpty()) {
        node = node.getNextNDFA(source.charAt(length));
        if (node == null) {
          break;
        }
        length++;
      } else {
        break;
      }
    }
    return length;
  }
}
