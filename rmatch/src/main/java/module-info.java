/**
 * Multi-pattern regular expression matching for Java 21 and later.
 *
 * <p>Start with the examples in {@link no.rmz.rmatch}. Use {@link no.rmz.rmatch.RMatch} for
 * callbacks with match positions or {@link no.rmz.rmatch.AsciiRuleSet} to find which rules occur in
 * an ASCII record.
 *
 * <p>This module exports only {@code no.rmz.rmatch}. Both APIs run in pure Java. The experimental
 * JNI and Vector API matchers require separate modules and explicit factory calls. Adding them to
 * the module path does not change the core factories.
 *
 * @see <a
 *     href="https://github.com/la3lma/rmatch/blob/main/docs/regex-syntax-and-semantics.md">Syntax
 *     and matching semantics on the main branch</a>
 * @see <a href="https://la3lma.github.io/rmatch-performance-measurements/">Benchmark results and
 *     methodology</a>
 */
module no.rmz.rmatch {
  requires java.logging;
  requires java.management;

  exports no.rmz.rmatch;
}
