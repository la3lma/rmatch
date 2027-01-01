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

import static no.rmz.rmatch.internal.Checks.checkNotNull;

import java.util.*;
import java.util.function.Consumer;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.compiler.FieldSearch;
import no.rmz.rmatch.compiler.PrefixSearch;
import no.rmz.rmatch.compiler.RequiredPrefix;
import no.rmz.rmatch.engine.fastpath.AsciiOptimizer;
import no.rmz.rmatch.engine.fastpath.StateSetBuffers;
import no.rmz.rmatch.engine.prefilter.AhoCorasickPrefilter;
import no.rmz.rmatch.engine.prefilter.LiteralHint;
import no.rmz.rmatch.engine.prefilter.LiteralPrefilter;
import no.rmz.rmatch.engine.prefilter.PrefilterSafety;
import no.rmz.rmatch.interfaces.*;
import no.rmz.rmatch.utils.RegexStringBuffer;

/**
 * Enhanced MatchEngine with fast-path optimizations for common cases.
 *
 * <p>This implementation integrates:
 *
 * <ul>
 *   <li>ASCII fast-lane: optimized character classification for ASCII input
 *   <li>State-set buffer reuse: thread-local scratch buffers to reduce allocations
 *   <li>Prefix filtering: AhoCorasick prefilter for literal substrings
 * </ul>
 *
 * <p>Enable via system property: {@code -Drmatch.engine=fastpath}
 */
final class FastPathMatchEngine implements MatchEngine {
  private static final int[] EMPTY_INT_ARRAY = new int[0];

  /** Number of characters covered by the two-character start-filter cache. */
  private static final int ASCII_LIMIT = 128;

  /**
   * Cache of start candidates keyed by the first two characters of a potential match. A regexp can
   * produce a match starting with characters (c1, c2) only if it is still alive in the DFA after
   * consuming both, or if it has a complete length-1 match on c1 alone (c1 reaches a terminal
   * state). Both are exact DFA properties, so this filter never changes match semantics — it only
   * avoids creating speculative matches that are guaranteed to die on the second character.
   *
   * <p>Rows are allocated lazily per first character; entries lazily per second character.
   * Invalidated in configurePrefilter, which runs whenever the pattern set changes.
   */
  @SuppressWarnings("unchecked")
  private final Set<Regexp>[][] twoCharStartCache = new Set[ASCII_LIMIT][];

  // The four assertion flags give 16 contexts. Allocate rows only as they occur.
  // NONE is an identity sentinel, distinct from a real position with all flags clear.
  private record AssertionStart(DFANode node, Set<Regexp> candidates) {}

  private AssertionStart[][] assertionStarts;
  private boolean wideStarts;

  private static int assertionIndex(final MatchContext context) {
    return (context.atLineStart() ? 1 : 0)
        | (context.atLineEnd() ? 2 : 0)
        | (context.atWordBoundaryBefore() ? 4 : 0)
        | (context.atWordBoundaryAfter() ? 8 : 0);
  }

  private AssertionStart assertionStart(final char ch, final MatchContext context) {
    if (ch >= ASCII_LIMIT) {
      return computeAssertionStart(ch, context);
    }
    final int bits = assertionIndex(context);
    if (assertionStarts == null) {
      assertionStarts = new AssertionStart[16][];
    }
    if (assertionStarts[bits] == null) {
      assertionStarts[bits] = new AssertionStart[ASCII_LIMIT];
    }
    final AssertionStart[] row = assertionStarts[bits];
    if (row[ch] == null) {
      row[ch] = computeAssertionStart(ch, context);
    }
    return row[ch];
  }

  private AssertionStart computeAssertionStart(final char ch, final MatchContext context) {
    final DFANode node = ns.getNextFromStartNode(ch, context);
    // In the standard compiler each expression owns a disjoint graph. Every regexp
    // in this first DFA state has just consumed ch under this exact context.
    if (wideStarts && node != null) {
      return new AssertionStart(node, node.getRegexps());
    }
    return new AssertionStart(
        node, node == null ? Set.of() : node.getRegexpsThatCanStartWith(ch, context));
  }

  /** The NodeStorage instance. */
  private final NodeStorage ns;

  /** Optional AhoCorasick prefilter (null if disabled). */
  private AhoCorasickPrefilter prefilter;

  // Small inputs do not reliably amortize construction of a dictionary index.
  private static final int MIN_DICTIONARY_SIZE = 128;
  private static final int MIN_DICTIONARY_INPUT = 64 * 1024;
  private final boolean standardCompiler;
  private Map<String, Regexp> pendingMixed;
  private Consumer<RegexStringBuffer> smallSearch;
  private Collection<Regexp> pendingPrefixes;
  private boolean exactDictionary;
  private AhoCorasickPrefilter dictionaryIndex;
  private PackedDictionary packed;

  /** Map from pattern IDs to Regexp objects. */
  private Map<Integer, Regexp> patternIdToRegexp;

  /** Whether prefiltering is enabled. */
  private final boolean prefilterEnabled;

  /**
   * Default minimum pattern count threshold for prefilter activation. Default 5000 is optimal based
   * on testing.
   */
  private static final int DEFAULT_PREFILTER_ACTIVATION_THRESHOLD = 5000;

  /** Sorted positions where matches should be started (when using prefilter). */
  private int[] candidatePositions = EMPTY_INT_ARRAY;

  private int candidatePositionCursor;

  /** Sorted positions that have mapped regexps and the aligned regexp sets. */
  private int[] mappedRegexPositions = EMPTY_INT_ARRAY;

  private List<Set<Regexp>> mappedRegexps = Collections.emptyList();
  private int mappedRegexCursor;

  /**
   * Create a new FastPathMatchEngine.
   *
   * @param ns the NodeStorage instance
   */
  public FastPathMatchEngine(final NodeStorage ns) {
    this(ns, true);
  }

  FastPathMatchEngine(final NodeStorage ns, final boolean standardCompiler) {
    this.standardCompiler = standardCompiler;
    this.ns = checkNotNull(ns, "NodeStorage can't be null");
    this.prefilterEnabled = "aho".equalsIgnoreCase(System.getProperty("rmatch.prefilter", "aho"));
  }

  /**
   * Configure the prefilter with pattern information.
   *
   * @param patterns map from pattern ID to pattern string
   * @param flags map from pattern ID to regex flags
   * @param regexpMappings map from pattern string to Regexp object
   */
  public void configurePrefilter(
      final Map<Integer, String> patterns,
      final Map<Integer, Integer> flags,
      final Map<String, Regexp> regexpMappings) {
    // The pattern set changed: cached two-character start candidates are stale.
    Arrays.fill(twoCharStartCache, null);
    assertionStarts = null;
    wideStarts = false;
    if (standardCompiler
        && ns.hasContextAssertions()
        && patterns.size() >= WideTransition.MIN_WIDTH
        && ns instanceof NodeStorageImpl storage) {
      storage.enableWideTransitions();
      wideStarts = true;
    }

    resetPrefilterCandidates();
    prefilter = null;
    dictionaryIndex = null;
    packed = null;
    smallSearch = null;
    pendingPrefixes = null;
    pendingMixed = null;
    patternIdToRegexp = null;
    exactDictionary = false;
    if (!prefilterEnabled || patterns.isEmpty()) {
      return;
    }

    final boolean assertions = ns.hasContextAssertions();
    final boolean general = !assertions && patterns.size() >= prefilterActivationThreshold();
    // An explicit threshold also limits the direct path, including when set to disable filtering.
    exactDictionary =
        patterns.size() >= MIN_DICTIONARY_SIZE
            && !assertions
            && (general || System.getProperty("rmatch.prefilter.threshold") == null)
            && patterns.values().stream().allMatch(FastPathMatchEngine::isPlainWord)
            && flags.values().stream().allMatch(flag -> flag == 0);
    if (!general && !exactDictionary) {
      // An explicit threshold or nonstandard compiler must retain its own matching semantics.
      if (standardCompiler
          && patterns.size() == regexpMappings.size()
          && patterns.size() < DEFAULT_PREFILTER_ACTIVATION_THRESHOLD
          && System.getProperty("rmatch.prefilter.threshold") == null
          && (patterns.size() < MIN_DICTIONARY_SIZE
              ? noSmallSearchFlags(flags)
              : noMixedSearchFlags(flags))) {
        if (patterns.size() < MIN_DICTIONARY_SIZE && !assertions) {
          smallSearch = compileSmallSearch(regexpMappings);
        } else if (patterns.size() > MIN_DICTIONARY_SIZE) {
          // Readers and short strings always use the original union. Avoid constructing
          // a second plan unless an eligible string actually arrives.
          pendingMixed = regexpMappings;
        }
      }
      return;
    }

    final List<LiteralHint> hints = new ArrayList<>();
    patternIdToRegexp = new HashMap<>(patterns.size());
    for (final Map.Entry<Integer, String> entry : patterns.entrySet()) {
      final int id = entry.getKey();
      final String regex = entry.getValue();
      final Regexp regexp = regexpMappings.get(regex);
      if (regexp != null) {
        patternIdToRegexp.put(id, regexp);
      } else {
        exactDictionary = false;
      }
      if (general) {
        LiteralPrefilter.extract(id, regex, flags.getOrDefault(id, 0))
            .filter(hint -> PrefilterSafety.isSafeHint(regex, hint))
            .ifPresent(hints::add);
      }
    }
    if (hints.size() == patterns.size()) {
      final boolean fullWords =
          exactDictionary
              && hints.stream().allMatch(h -> h.literal().equals(patterns.get(h.patternId())));
      if (fullWords
          && patterns.size() == regexpMappings.size()
          && patterns.entrySet().stream()
              .allMatch(
                  e -> e.getValue().equals(patternIdToRegexp.get(e.getKey()).getRexpString()))) {
        packed = packDictionary(true);
        if (packed != null) return;
      }
      prefilter = new AhoCorasickPrefilter(hints);
      if (fullWords) dictionaryIndex = prefilter;
    } else if (!exactDictionary) {
      patternIdToRegexp = null;
    }
  }

  // Mixed sets can end up on the general path. Avoid linking a new stream pipeline
  // for inputs that may never use the dictionary.
  private static boolean noMixedSearchFlags(final Map<Integer, Integer> flags) {
    for (int flag : flags.values()) {
      if (flag != 0) {
        return false;
      }
    }
    return true;
  }

  private static boolean noSmallSearchFlags(final Map<Integer, Integer> flags) {
    // The plan is built lazily. Skip stream setup on a one-pattern first scan.
    if (flags.size() == 1) {
      return flags.values().iterator().next() == 0;
    }
    return flags.values().stream().allMatch(flag -> flag == 0);
  }

  // Other platforms retain the JDK search. In particular it wins on x86 after warmup.
  private static boolean supportsPairFilter() {
    try {
      return "aarch64".equals(System.getProperty("os.arch"))
          && "Mac OS X".equals(System.getProperty("os.name"));
    } catch (SecurityException ignored) {
      return false;
    }
  }

  // Check the shape here so unrelated single expressions never load TripleSearch.
  private static boolean isAsciiTriple(final String word) {
    return word.length() == 3 && (word.charAt(0) | word.charAt(1) | word.charAt(2)) <= 127;
  }

  private static Consumer<RegexStringBuffer> compileLiterals(final Map<String, Regexp> mappings) {
    if (mappings.size() == 1) {
      final var entry = mappings.entrySet().iterator().next();
      if (entry.getKey() != null
          && isAsciiTriple(entry.getKey())
          && SmallLiteralSearch.isLiteralEntry(entry.getKey(), entry.getValue())) {
        return new TripleSearch(entry.getValue(), supportsPairFilter());
      }
    }
    final SmallLiteralSearch literals = SmallLiteralSearch.compile(mappings);
    if (literals != null) {
      final Consumer<RegexStringBuffer> blocks = literals.blocks();
      return blocks != null ? blocks : literals::scan;
    }
    return AsciiCaseSearch.compile(mappings);
  }

  private Consumer<RegexStringBuffer> compileSmallSearch(final Map<String, Regexp> mappings) {
    final var search = compileLiterals(mappings);
    if (search != null) {
      return search;
    }
    if (mappings.values().stream().anyMatch(term -> term == null || !term.isCompiled())) {
      return null;
    }
    final FieldSearch fields = FieldSearch.compile(mappings);
    if (fields != null) {
      return fields::scan;
    }
    if (mappings.size() == 1) {
      final Regexp only = mappings.values().iterator().next();
      final String prefix = RequiredPrefix.find(only);
      if (prefix != null) {
        return input -> matchSingle(input, only, prefix);
      }
      // This is the standard compiler, one expression and no positional assertions.
      return input -> new SingleSearch(this, ns, only, input).scan();
    } else {
      // Defer subset construction until a string is long enough to use it.
      pendingPrefixes = List.copyOf(mappings.values());
    }
    return null;
  }

  // Each standard registration has its own NDFA. Attach the one non-word root to a
  // separate start node so the existing single-expression engine can scan it independently.
  // The original union still handles short strings and all other buffers.
  private Consumer<RegexStringBuffer> compileMixedDictionary(final Map<String, Regexp> mappings) {
    Regexp residual = null;
    for (final var entry : mappings.entrySet()) {
      final Regexp term = entry.getValue();
      if (!(term instanceof RegexpImpl)
          || !term.isCompiled()
          || !term.getRexpString().equals(entry.getKey())) {
        return null;
      }
      if (!isPlainWord(entry.getKey())) {
        if (residual != null) {
          return null;
        }
        residual = term;
      }
    }
    if (residual == null) {
      return null;
    }

    final NodeStorageImpl storage = new NodeStorageImpl();
    storage.addToStartnode(residual.getMyNode());
    if (residual.usesContextAssertions()) {
      storage.markContextAssertionsUsed();
    }
    final FastPathMatchEngine single = new FastPathMatchEngine(storage);
    final String source = residual.getRexpString();
    single.configurePrefilter(Map.of(0, source), Map.of(0, 0), Map.of(source, residual));

    // The below-threshold dictionary is lazy and never filters the original union.
    patternIdToRegexp = new HashMap<>(mappings.size());
    for (final Regexp term : mappings.values()) {
      if (term != residual) {
        patternIdToRegexp.put(patternIdToRegexp.size(), term);
      }
    }
    return input -> {
      matchDictionary(input);
      single.match(input);
    };
  }

  // Deliberately exclude escapes, character classes, flags and every regexp operator.
  private static boolean isPlainWord(final String pattern) {
    for (int i = 0; i < pattern.length(); i++) {
      final char c = pattern.charAt(i);
      if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_')) {
        return false;
      }
    }
    return !pattern.isEmpty();
  }

  /**
   * With a single expression, each start has exactly one possible result: the last terminal reached
   * before that start dies or the input ends. There is no competition between expressions. Search
   * for the required prefix and resume the real DFA there. Always try overlapping starts.
   */
  private void matchSingle(
      final RegexStringBuffer input, final Regexp regexp, final String prefix) {
    final String text = input.getString(0, input.getLength());
    int start = text.indexOf(prefix);
    if (start < 0) {
      return;
    }
    DFANode prefixState = ns.getNextFromStartNode(prefix.charAt(0));
    for (int i = 1; prefixState != null && i < prefix.length(); i++) {
      prefixState = prefixState.getNext(prefix.charAt(i), ns);
    }
    if (prefixState == null) {
      return;
    }
    for (; start >= 0; start = text.indexOf(prefix, start + 1)) {
      final int lastEnd = longestEnd(text, start + prefix.length(), prefixState, regexp);
      if (lastEnd >= 0) {
        regexp.performActions(input, start, lastEnd);
      }
    }
  }

  // Extending a match may pass through a nonterminal state before failing or reaching EOF.
  // Preserve the last accepting end just as MatchImpl does on the general path.
  private int longestEnd(
      final String text, final int afterPrefix, final DFANode prefixState, final Regexp regexp) {
    DFANode state = prefixState;
    int end = state.isTerminalFor(regexp) ? afterPrefix - 1 : -1;
    for (int pos = afterPrefix; pos < text.length(); pos++) {
      state = state.getNext(text.charAt(pos), ns);
      if (state == null) {
        break;
      }
      if (state.isFailingFor(regexp)) {
        return -1;
      }
      if (state.isTerminalFor(regexp)) {
        end = pos;
      }
    }
    return end;
  }

  private PackedDictionary packDictionary(boolean large) {
    if (!standardCompiler
        || System.getProperty("rmatch.prefilter.threshold") != null
        || !patternIdToRegexp.values().stream()
            .allMatch(r -> r instanceof RegexpImpl && r.isCompiled())) {
      return null;
    }
    return PackedDictionary.build(patternIdToRegexp, large);
  }

  private void matchDictionary(final RegexStringBuffer input) {
    // Below the general threshold keep construction lazy until the first long string.
    if (packed == null && dictionaryIndex == null && prefilter == null) {
      packed = packDictionary(false);
    }
    if (packed != null) {
      packed.scan(input);
      return;
    }
    if (dictionaryIndex == null) {
      final List<LiteralHint> words = new ArrayList<>(patternIdToRegexp.size());
      patternIdToRegexp.forEach(
          (id, regexp) ->
              words.add(new LiteralHint(id, regexp.getRexpString(), 0, false, false, 0)));
      dictionaryIndex = new AhoCorasickPrefilter(words);
    }
    // Whole case-sensitive words need no DFA verification. Regexp expects inclusive ends.
    dictionaryIndex.forEachHit(
        input.getString(0, input.getLength()),
        (hint, end, length) ->
            patternIdToRegexp.get(hint.patternId()).performActions(input, end - length, end - 1));
  }

  @Override
  public void match(final Buffer b) {
    checkNotNull(b, "Buffer can't be null");

    if (b instanceof RegexStringBuffer input && input.getLength() >= MIN_DICTIONARY_INPUT) {
      if (smallSearch != null) {
        smallSearch.accept(input);
        return;
      }
      if (exactDictionary) {
        matchDictionary(input);
        return;
      }
      if (pendingMixed != null) {
        smallSearch = compileMixedDictionary(pendingMixed);
        pendingMixed = null;
        if (smallSearch != null) {
          smallSearch.accept(input);
          return;
        }
      }
      if (pendingPrefixes != null) {
        final PrefixSearch prefixes = PrefixSearch.compile(pendingPrefixes);
        pendingPrefixes = null;
        if (prefixes != null) {
          smallSearch = prefixes::scan;
          prefixes.scan(input);
          return;
        }
      }
    }

    // Preserve the established fast-path warmup behavior without keeping an unused local.
    StateSetBuffers.get();

    final Set<MatchSet> activeMatchSets = new HashSet<>();

    try {
      scan(b, activeMatchSets);
      activeMatchSets.clear();
    } finally {
      // The index is reusable. Per-input candidates can be large, and later dictionary
      // scans bypass the general prefilter entirely.
      resetPrefilterCandidates();
      if (!activeMatchSets.isEmpty()) {
        MatchSetImpl.discardPending(activeMatchSets);
      }
    }
  }

  private void scan(final Buffer source, final Set<MatchSet> activeMatchSets) {
    final Buffer filtered = preparePrefilterForMatch(source);
    final boolean prefilterActive = filtered != null;
    final Buffer b = prefilterActive ? filtered : source;
    final boolean contextAssertions = ns.hasContextAssertions();

    // Get a reusable holder for runnable matches
    final RunnableMatchesHolderImpl runnableMatches = new RunnableMatchesHolderImpl();

    if (contextAssertions) {
      scanWithAssertions(b, activeMatchSets, runnableMatches);
    } else {
      for (long pos = 0; b.hasCharAt(pos); pos++) {
        // Only candidate starts matter while idle. Live matches must see every character,
        // even after the last candidate, so they can finish and deliver their callbacks.
        if (prefilterActive && activeMatchSets.isEmpty()) {
          candidatePositionCursor =
              advanceCursor(candidatePositions, candidatePositionCursor, (int) pos);
          if (candidatePositionCursor == candidatePositions.length) {
            break;
          }
          pos = candidatePositions[candidatePositionCursor];
        }
        final Character nextChar = b.charAt(pos);
        // No assertion context or prefilter cursor to advance in this case.
        if (!prefilterActive
            && activeMatchSets.isEmpty()
            && ns.getNextFromStartNode(nextChar) == null) {
          continue;
        }
        final int currentPos = (int) pos;
        if (AsciiOptimizer.isAscii(nextChar)) {
          matcherProgressAscii(
              b,
              nextChar,
              currentPos,
              activeMatchSets,
              runnableMatches,
              prefilterActive,
              MatchContext.NONE);
        } else {
          matcherProgressUnicode(
              b,
              nextChar,
              currentPos,
              activeMatchSets,
              runnableMatches,
              prefilterActive,
              MatchContext.NONE);
        }
      }
    }

    // Handle stragglers
    for (final MatchSet ms : activeMatchSets) {
      performMatches(b, ms.getMatches(), true);
    }
  }

  private void scanWithAssertions(
      final Buffer b,
      final Set<MatchSet> activeMatchSets,
      final RunnableMatchesHolderImpl runnableMatches) {
    if (wideStarts && b instanceof RegexStringBuffer) {
      scanWide(b, activeMatchSets, runnableMatches);
      return;
    }
    Character previousChar = null;
    for (long pos = 0; b.hasCharAt(pos); pos++) {
      final Character nextChar = b.charAt(pos);
      final int currentPos = (int) pos;
      final MatchContext context = contextForPosition(b, pos, previousChar, nextChar);
      if (AsciiOptimizer.isAscii(nextChar)) {
        matcherProgressAscii(
            b, nextChar, currentPos, activeMatchSets, runnableMatches, false, context);
      } else {
        matcherProgressUnicode(
            b, nextChar, currentPos, activeMatchSets, runnableMatches, false, context);
      }
      previousChar = nextChar;
    }
  }

  private void scanWide(Buffer b, Set<MatchSet> active, RunnableMatchesHolderImpl ready) {
    PendingStarts pending = new PendingStarts();
    Character previous = null;
    for (int pos = 0; b.hasCharAt(pos); pos++) {
      Character ch = b.charAt(pos);
      MatchContext context = contextForPosition(b, pos, previous, ch);
      ready.clear();
      // Progress the existing histories first. A newly accepted group has already
      // consumed this character, so its individual sets wait until the next step.
      if (!active.isEmpty()) {
        Iterator<MatchSet> it = active.iterator();
        while (it.hasNext()) {
          MatchSet set = it.next();
          set.progress(ns, ch, pos, ready, context);
          if (!set.hasMatches()) {
            it.remove();
          }
        }
      }
      pending.advance(ns, ch, pos, context, active, ready);
      AssertionStart seed = assertionStart(ch, context);
      if (seed.node() != null && !seed.candidates().isEmpty()) {
        assert seed.candidates() == seed.node().getRegexps();
        pending.start(seed.node(), pos, context, active);
      }
      if (ready.hasMatches()) {
        performMatches(b, ready.getMatches(), false);
      }
      previous = ch;
    }
    // Only active histories can have an answer at EOF. The caller drains those.
  }

  boolean hasPrefilterCandidatesForTesting() {
    return candidatePositions.length != 0
        || mappedRegexPositions.length != 0
        || !mappedRegexps.isEmpty();
  }

  boolean hasConfiguredPrefilterForTesting() {
    return hasGeneralPrefilter();
  }

  private boolean hasGeneralPrefilter() {
    return prefilter != null || (packed != null && packed.replacesPrefilter());
  }

  /**
   * Optimized matching progress for ASCII characters.
   *
   * <p>Uses fast character classification and optimized buffer operations.
   */
  private void matcherProgressAscii(
      final Buffer b,
      final Character currentChar,
      final int currentPos,
      final Set<MatchSet> activeMatchSets,
      final RunnableMatchesHolderImpl runnableMatches,
      final boolean prefilterActive,
      final MatchContext context) {

    // Hot path: called once per input character. Internal invariants (non-null char,
    // non-negative position) are guaranteed by the match() loop, so no precondition
    // checks here.

    // Clear runnable matches
    runnableMatches.clear();

    // Progress active match sets
    if (!activeMatchSets.isEmpty()) {
      final Iterator<MatchSet> progress = activeMatchSets.iterator();
      while (progress.hasNext()) {
        final MatchSet ms = progress.next();
        if (context == MatchContext.NONE) {
          ms.progress(ns, currentChar, currentPos, runnableMatches);
        } else {
          ms.progress(ns, currentChar, currentPos, runnableMatches, context);
        }
        if (!ms.hasMatches()) {
          progress.remove();
        }
      }
    }

    // Check if we should start new matches at this position
    boolean shouldStartMatch = true;

    if (prefilterActive) {
      candidatePositionCursor =
          advanceCursor(candidatePositions, candidatePositionCursor, currentPos);
      shouldStartMatch =
          candidatePositionCursor < candidatePositions.length
              && candidatePositions[candidatePositionCursor] == currentPos;
    }

    if (shouldStartMatch) {
      final AssertionStart start =
          context == MatchContext.NONE ? null : assertionStart(currentChar, context);
      final DFANode startNode = start == null ? ns.getNextFromStartNode(currentChar) : start.node();
      if (startNode != null) {
        final Set<Regexp> candidateRegexps;
        if (start != null) {
          candidateRegexps = start.candidates();
        } else if (prefilterActive) {
          mappedRegexCursor = advanceCursor(mappedRegexPositions, mappedRegexCursor, currentPos);
          if (mappedRegexCursor < mappedRegexPositions.length
              && mappedRegexPositions[mappedRegexCursor] == currentPos) {
            candidateRegexps = mappedRegexps.get(mappedRegexCursor);
          } else {
            candidateRegexps = startCandidates(b, currentPos, currentChar, startNode);
          }
        } else {
          candidateRegexps = startCandidates(b, currentPos, currentChar, startNode);
        }

        if (!candidateRegexps.isEmpty()) {
          final MatchSet ms =
              new MatchSetImpl(currentPos, startNode, currentChar, candidateRegexps, context);
          if (ms.hasMatches()) {
            activeMatchSets.add(ms);
          }
        }
      }
    }

    // Built-in matches start active. Progress either keeps them active or removes them,
    // staging any final result before it returns. Only custom implementations can leave
    // an inactive match for finalCommit to discover. EOF is drained separately in scan.
    if (!standardCompiler && !activeMatchSets.isEmpty()) {
      final Iterator<MatchSet> msIterator = activeMatchSets.iterator();
      while (msIterator.hasNext()) {
        final MatchSet ms = msIterator.next();
        ms.finalCommit(runnableMatches);
        if (!ms.hasMatches()) {
          msIterator.remove();
        }
      }
    }
    // The last set can queue a callback on the same step that removes it.
    if (runnableMatches.hasMatches()) {
      performMatches(b, runnableMatches.getMatches(), false);
    }
  }

  /**
   * Matching progress for non-ASCII characters.
   *
   * <p>Falls back to standard processing for Unicode characters.
   */
  private void matcherProgressUnicode(
      final Buffer b,
      final Character currentChar,
      final int currentPos,
      final Set<MatchSet> activeMatchSets,
      final RunnableMatchesHolderImpl runnableMatches,
      final boolean prefilterActive,
      final MatchContext context) {
    // For now, use the same logic as ASCII
    // Could be optimized differently for Unicode in the future
    matcherProgressAscii(
        b, currentChar, currentPos, activeMatchSets, runnableMatches, prefilterActive, context);
  }

  /**
   * Prepare prefilter candidates for a match invocation.
   *
   * @return the input for candidate verification, or null for a normal forward scan
   */
  private Buffer preparePrefilterForMatch(final Buffer b) {
    if (ns.hasContextAssertions() || !prefilterEnabled || !hasGeneralPrefilter()) {
      return null;
    }
    candidatePositionCursor = 0;
    mappedRegexCursor = 0;
    if (b instanceof RegexStringBuffer input) {
      runPrefilterScan(input.getString(0, input.getLength()));
      return b;
    }
    final PrefilterInput snapshot = PrefilterInput.capture(b);
    runPrefilterScan(snapshot.text());
    return snapshot;
  }

  /** Run prefilter scan to identify candidate positions. */
  private void runPrefilterScan(final String text) {
    final Map<Integer, Set<Regexp>> mappedRegexpsByPosition = new HashMap<>();
    final Set<Integer> candidatePositionSet;
    if (packed != null) {
      packed.collectCandidates(text, mappedRegexpsByPosition);
      candidatePositionSet = mappedRegexpsByPosition.keySet();
    } else {
      candidatePositionSet = new HashSet<>();
      for (final AhoCorasickPrefilter.Candidate candidate : prefilter.scan(text)) {
        final int startPos = candidate.startIndexForMatch();
        if (startPos >= 0) {
          candidatePositionSet.add(startPos);

          if (patternIdToRegexp != null) {
            final Regexp regexp = patternIdToRegexp.get(candidate.patternId());
            if (regexp != null) {
              mappedRegexpsByPosition.computeIfAbsent(startPos, k -> new HashSet<>()).add(regexp);
            }
          }
        }
      }
    }

    candidatePositions = candidatePositionSet.stream().mapToInt(Integer::intValue).toArray();
    Arrays.sort(candidatePositions);

    if (mappedRegexpsByPosition.isEmpty()) {
      mappedRegexPositions = EMPTY_INT_ARRAY;
      mappedRegexps = Collections.emptyList();
      return;
    }

    mappedRegexPositions =
        mappedRegexpsByPosition.keySet().stream().mapToInt(Integer::intValue).toArray();
    Arrays.sort(mappedRegexPositions);

    final List<Set<Regexp>> orderedRegexps = new ArrayList<>(mappedRegexPositions.length);
    for (final int position : mappedRegexPositions) {
      orderedRegexps.add(mappedRegexpsByPosition.get(position));
    }
    mappedRegexps = orderedRegexps;
  }

  /** Perform match actions. */
  private static void performMatches(
      final Buffer b, final Collection<Match> matches, final Boolean bePermissive) {
    checkNotNull(matches);
    checkNotNull(b);
    for (final Match match : matches) {
      if (bePermissive) {
        match.setInactive();
      }
      performMatch(b, match);
      if (bePermissive) {
        match.abandon(null);
      }
    }
  }

  /** Perform a single match action. */
  private static void performMatch(final Buffer b, final Match m) {
    checkNotNull(m);
    checkNotNull(b);
    if (m.isFinal()) {
      final int start = m.getStart();
      final int end = m.getEnd();
      final Regexp regexp = m.getRegexp();
      regexp.performActions(PrefilterInput.original(b), start, end);
    }
  }

  private void resetPrefilterCandidates() {
    candidatePositions = EMPTY_INT_ARRAY;
    mappedRegexPositions = EMPTY_INT_ARRAY;
    mappedRegexps = Collections.emptyList();
    candidatePositionCursor = 0;
    mappedRegexCursor = 0;
  }

  private static int advanceCursor(final int[] positions, int cursor, final int currentPos) {
    while (cursor < positions.length && positions[cursor] < currentPos) {
      cursor++;
    }
    return cursor;
  }

  /**
   * Compute the set of regexps worth starting a match for at the current position, using up to two
   * characters of context read directly from the buffer.
   *
   * <p>Falls back to the one-character filter at end of input or for non-ASCII characters — so this
   * is purely an optimization layer, never a semantic change.
   */
  Set<Regexp> startCandidates(
      final Buffer b, final int currentPos, final char c1, final DFANode startNode) {
    final Set<Regexp> oneChar = startNode.getRegexpsThatCanStartWith(c1);
    if (oneChar.isEmpty() || c1 >= ASCII_LIMIT) {
      return oneChar;
    }
    if (!b.hasCharAt(currentPos + 1L)) {
      // Last character of the buffer: only length-1 matches are possible, but the
      // one-character set is a safe (and tiny-cost) over-approximation here.
      return oneChar;
    }
    final char c2 = b.charAt(currentPos + 1L);
    if (c2 >= ASCII_LIMIT) {
      return oneChar;
    }

    Set<Regexp>[] row = twoCharStartCache[c1];
    if (row == null) {
      @SuppressWarnings("unchecked")
      final Set<Regexp>[] newRow = new Set[ASCII_LIMIT];
      row = newRow;
      twoCharStartCache[c1] = row;
    }
    Set<Regexp> cached = row[c2];
    if (cached == null) {
      cached = computeTwoCharCandidates(oneChar, startNode, c2);
      row[c2] = cached;
    }
    return cached;
  }

  /**
   * Exact two-character candidate set: regexps from the one-character set that either survive the
   * DFA transition on the second character, or already have a complete length-1 match after the
   * first character (terminal at the start node's successor).
   */
  private Set<Regexp> computeTwoCharCandidates(
      final Set<Regexp> oneChar, final DFANode startNode, final char c2) {
    if (!(startNode instanceof DFANodeImpl startNodeImpl)) {
      // Unknown DFA node implementation: no safe way to read terminal sets cheaply.
      return oneChar;
    }
    final Set<Regexp> terminalAfterOneChar = startNodeImpl.getTerminalRegexpsCached();
    final DFANode afterTwoChars = startNode.getNext(c2, ns);
    final Set<Regexp> aliveAfterTwoChars =
        afterTwoChars == null ? Collections.emptySet() : afterTwoChars.getRegexps();

    final Set<Regexp> result = new HashSet<>();
    for (final Regexp r : oneChar) {
      if (aliveAfterTwoChars.contains(r) || terminalAfterOneChar.contains(r)) {
        result.add(r);
      }
    }
    if (result.size() == oneChar.size()) {
      // Nothing was filtered; share the existing set instead of a copy.
      return oneChar;
    }
    return Collections.unmodifiableSet(result);
  }

  private static MatchContext contextForPosition(
      final Buffer b,
      final long currentPos,
      final Character previousChar,
      final Character currentChar) {
    final Character nextChar = b.hasCharAt(currentPos + 1) ? b.charAt(currentPos + 1) : null;
    return MatchContext.forPosition((int) currentPos, previousChar, currentChar, nextChar);
  }

  private static int prefilterActivationThreshold() {
    try {
      return Math.max(
          1,
          Integer.parseInt(
              System.getProperty(
                  "rmatch.prefilter.threshold",
                  String.valueOf(DEFAULT_PREFILTER_ACTIVATION_THRESHOLD))));
    } catch (NumberFormatException ignored) {
      return DEFAULT_PREFILTER_ACTIVATION_THRESHOLD;
    }
  }
}
