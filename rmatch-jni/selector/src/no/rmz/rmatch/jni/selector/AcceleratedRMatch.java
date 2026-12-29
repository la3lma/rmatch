// SPDX-License-Identifier: Apache-2.0
package no.rmz.rmatch.jni.selector;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Buffer;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.RegexpParserException;
import no.rmz.rmatch.jni.NativeMatchers;
import no.rmz.rmatch.jni.bytes.ByteLiteralSets;
import no.rmz.rmatch.jni.events.FieldSets;
import no.rmz.rmatch.jni.events.LiteralSets;
import no.rmz.rmatch.jni.filters.FilterMatchers;
import no.rmz.rmatch.jni.filters.PreparedGapMatchers;
import no.rmz.rmatch.jni.prepared.PreparedLiteralMatchers;
import no.rmz.rmatch.jni.structures.IdentifierMatchers;
import no.rmz.rmatch.jni.structures.KeywordMatchers;
import no.rmz.rmatch.jni.structures.StructureMatchers;
import no.rmz.rmatch.jni.structures.StructureSupport;
import no.rmz.rmatch.jni.tuples.ByteAnchoredFields;
import no.rmz.rmatch.jni.tuples.ByteTupleFields;
import no.rmz.rmatch.jni.tuples.FieldSupport;
import no.rmz.rmatch.jni.tuples.TupleFields;
import no.rmz.rmatch.jni.wide.WideMatchers;

/**
 * Experimental, explicit selection of one single-worker factory for a complete rule list.
 * The selected matcher checks each actual input and can still use its ordinary Java path.
 * Registration never scans a document or runs an action to measure competing implementations.
 */
public final class AcceleratedRMatch {
  private static final int STRING = 0, LATIN1 = 1, REUSED_STRING = 2;
  private final List<String> rules;
  private final int input;
  private final String route;

  /** Snapshot the complete pattern list. Pass ordinary string buffers to the matcher. */
  public static AcceleratedRMatch forStrings(List<String> rules) {
    return new AcceleratedRMatch(rules, STRING);
  }

  /** Select a matcher and compatible byte views. Each unsigned byte is one character. */
  public static AcceleratedRMatch forLatin1(List<String> rules) {
    return new AcceleratedRMatch(rules, LATIN1);
  }

  /** Permit an extra projection when repeatedly searching the same text. */
  public static AcceleratedRMatch forRepeatedStrings(List<String> rules) {
    return new AcceleratedRMatch(rules, REUSED_STRING);
  }

  private AcceleratedRMatch(List<String> expressions, int input) {
    this.input = input;
    rules = List.copyOf(expressions);
    int n = rules.size();
    if (n == 0 || n > 1024 || !"fastpath".equalsIgnoreCase(System.getProperty("rmatch.engine", "fastpath"))) {
      route = "java";
    } else if (input == LATIN1) {
      route = byteRoute(rules, n);
    } else {
      route = Text.route(rules, n, input == REUSED_STRING);
    }
  }

  private static String byteRoute(List<String> rules, int n) {
    if (n < 4 || n > 16) return "java";
    // A key containing a left bracket cannot be a byte literal.
    // A field set can only use the tuple or run scanner if every rule has a class.
    boolean field = rules.get(0).indexOf('[') >= 0;
    if (!field && ByteLiteralSets.supports(rules)) return "direct";
    if (field && n >= 5) {
      String candidate = byteFields(rules, n);
      if (candidate != null) return candidate;
    }
    if (FieldSupport.anchored(rules)) return "anchored";
    return "java";
  }

  // Only run a second parser if the anchored scanner could also fit.
  // Otherwise the factory itself makes the full check during add().
  private static String byteFields(List<String> rules, int n) {
    boolean anchorPossible = n <= 8;
    boolean tuple = false;
    for (String rule : rules) {
      if (rule.length() > 134 || rule.indexOf('[') < 0) return null;
      if (!rule.contains("[0-9]") && !rule.contains("[A-Z]+")) return null;
      if (rule.contains("\\[") || rule.contains("\\]")) anchorPossible = false;
      if (rule.startsWith("[0-9]{")) tuple = true;
    }
    return preferredField(rules, tuple, anchorPossible);
  }

  private static String preferredField(List<String> rules, boolean tuple, boolean anchorPossible) {
    if (tuple) {
      return !anchorPossible || FieldSupport.tuple(rules, true) ? "tuples-byte" : null;
    }
    return !anchorPossible || FieldSupport.runs(rules) ? "runs-byte" : null;
  }

  private static final class Text {
    static String route(List<String> rules, int n, boolean reuse) {
      if (n == 1) {
        String candidate = singleRule(rules.get(0), reuse);
        if (candidate != null) return candidate;
      }
      String keys = literalSet(rules, n, reuse);
      if (keys != null) return keys;
      return structured(rules, n);
    }

    private static String singleRule(String rule, boolean reuse) {
      if (triple(rule)) return reuse ? "prepared" : "triples";
      if (FilterMatchers.supportsGap(rule)) return reuse ? "prepared-gap" : "filters";
      return WideMatchers.supports(rule) ? "wide" : null;
    }

    private static String literalSet(List<String> rules, int n, boolean reuse) {
      // A complete case family is more specific than a set of short keywords.
      if (n >= 8 && n <= 64 && (n & (n - 1)) == 0 && FilterMatchers.supportsCaseFamily(rules)) {
        return reuse ? "prepared" : "filters";
      }
      // At 16 keys prefer the candidate that can also accelerate compact strings.
      if (n >= 4 && n <= 16 && LiteralSets.supports(rules)) return "literals";
      return dictionary(rules, n);
    }

    private static String dictionary(List<String> rules, int n) {
      if (n >= 128 && IdentifierMatchers.mayApply(rules) && distinct(rules)) return "idents";
      if (n >= 16 && n <= 96 && KeywordMatchers.mayApply(rules) && distinct(rules)) return "keywords";
      return null;
    }

    private static String structured(List<String> rules, int n) {
      if (n <= 64 && StructureMatchers.mayApply(rules) && StructureSupport.supports(rules)) {
        return "struct";
      }
      if (n >= 4 && n <= 16) {
        if (FieldSupport.tuple(rules, false)) return "tuple";
        if (FieldSets.supports(rules)) return "fields";
      }
      return "java";
    }

    private static boolean distinct(List<String> rules) {
      return new HashSet<>(rules).size() == rules.size();
    }

    private static boolean triple(String rule) {
      if (rule.length() != 3) return false;
      for (int i = 0; i < 3; i++) {
        char c = rule.charAt(i);
        if (c > 127 || !Character.isLetterOrDigit(c)) return false;
      }
      return true;
    }
  }

  /** Factory identifier for diagnostics. This does not imply a native scan. */
  public String route() { return route; }

  /** Human-readable explanation, without evaluating any callback or reading a buffer. */
  public String explain() {
    return Details.describe(route, input, rules.size());
  }

  private static final class Details {
    static String describe(String route, int input, int count) {
      String kind = input == STRING ? "STRING" : input == LATIN1 ? "LATIN1" : "REUSED_STRING";
      return kind + ", " + count + " rules. " + reason(route) + guard(route);
    }

    private static String reason(String route) {
      return switch (route) {
        case "direct" -> "ByteLiteralSets for distinct literal byte keys";
        case "tuples-byte" -> "ByteTupleFields for possible decimal fields and a fixed tuple";
        case "runs-byte" -> "ByteTupleFields.newRunMatcher for possible delimited runs";
        case "anchored" -> "ByteAnchoredFields for anchored byte fields";
        case "triples" -> "NativeMatchers for one three-character ASCII literal";
        case "prepared" -> "PreparedLiteralMatchers for a triple or all case spellings";
        case "prepared-gap" -> "PreparedGapMatchers for a whitespace gap";
        case "wide" -> "WideMatchers for a literal beyond Latin-1";
        case "filters" -> "FilterMatchers for a whitespace gap or all case spellings";
        case "literals" -> "LiteralSets for distinct keys, including on compact strings";
        case "tuple" -> "TupleFields for decimal fields and a fixed tuple";
        case "fields" -> "FieldSets for anchored string fields";
        case "idents" -> "IdentifierMatchers for literal identifiers";
        case "keywords" -> "KeywordMatchers for short literal keywords";
        case "struct" -> "StructureMatchers for delimited identifiers";
        default -> "RMatch.newSingleMatcher because no enabled specialization fits the full set";
      };
    }

    private static String guard(String route) {
      return switch (route) {
        case "java" -> "";
        case "direct", "tuples-byte", "runs-byte", "anchored" -> ". Needs a matching byte view of at least 4 bytes";
        case "prepared", "prepared-gap" -> ". Needs a prepared view of at least 16384 UTF-16 units";
        case "literals", "tuple", "fields" -> ". Needs a string buffer of at least 16384 UTF-16 units";
        default -> ". Needs a string buffer of at least 16384 UTF-16 units and a sample above U+00FF";
      };
    }
  }

  /**
   * Register each expression with the action returned for its zero-based index.
   * Action identity and duplicate handling follow Matcher.add. A failure closes the
   * partial matcher. Use the returned matcher directly in try-with-resources.
   */
  public Matcher compile(IntFunction<? extends Action> actions) throws RegexpParserException {
    Objects.requireNonNull(actions);
    Matcher matcher = create();
    try {
      for (int i = 0; i < rules.size(); i++) {
        matcher.add(rules.get(i), Objects.requireNonNull(actions.apply(i)));
      }
      return matcher;
    } catch (RegexpParserException | RuntimeException | Error failure) {
      matcher.close();
      throw failure;
    }
  }

  private Matcher create() {
    return switch (route) {
      case "direct" -> ByteLiteralSets.newSingleMatcher();
      case "tuples-byte" -> ByteTupleFields.newSingleMatcher();
      case "runs-byte" -> ByteTupleFields.newRunMatcher();
      case "anchored" -> ByteAnchoredFields.newSingleMatcher();
      case "triples" -> NativeMatchers.newSingleMatcher();
      case "prepared" -> PreparedLiteralMatchers.newSingleMatcher();
      case "prepared-gap" -> PreparedGapMatchers.newSingleMatcher();
      case "wide" -> WideMatchers.newSingleMatcher();
      case "filters" -> FilterMatchers.newSingleMatcher();
      case "literals" -> LiteralSets.newSingleMatcher();
      case "tuple" -> TupleFields.newSingleMatcher();
      case "fields" -> FieldSets.newSingleMatcher();
      case "idents" -> IdentifierMatchers.newSingleMatcher();
      case "keywords" -> KeywordMatchers.newSingleMatcher();
      case "struct" -> StructureMatchers.newSingleMatcher();
      case "java" -> RMatch.newSingleMatcher();
      default -> throw new AssertionError(route);
    };
  }

  /** Borrow stable bytes for the lifetime of all readers. Each byte maps to one character. */
  public Buffer wrapLatin1(byte[] bytes) {
    if (input != LATIN1) throw new IllegalStateException("Select LATIN1 for byte input");
    return switch (route) {
      case "direct" -> ByteLiteralSets.wrapLatin1(bytes);
      case "anchored" -> ByteAnchoredFields.wrapLatin1(bytes);
      default -> ByteTupleFields.wrapLatin1(bytes);
    };
  }

  /** Snapshot bytes so the source array can be reused immediately. */
  public Buffer copyLatin1(byte[] bytes) {
    if (input != LATIN1) throw new IllegalStateException("Select LATIN1 for byte input");
    return wrapLatin1(bytes.clone());
  }

  /** Prepare a reusable string view only if the selected strategy needs a projection. */
  public Buffer prepare(String text) {
    if (input != REUSED_STRING) throw new IllegalStateException("Select REUSED_STRING");
    if (text.length() >= 16_384) {
      if (route.equals("prepared")) return PreparedLiteralMatchers.prepare(text);
      if (route.equals("prepared-gap")) return PreparedGapMatchers.prepare(text);
    }
    return RMatch.stringBuffer(text);
  }
}
