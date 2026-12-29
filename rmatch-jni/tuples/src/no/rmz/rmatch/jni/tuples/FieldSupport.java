package no.rmz.rmatch.jni.tuples;

import java.util.List;

/** Check complete field rule sets without loading a native library or inspecting input. */
public final class FieldSupport {
  private FieldSupport() {}

  private static boolean distinct(List<String> rules, int min, int max) {
    if (rules == null || rules.size() < min || rules.size() > max) return false;
    // At most sixteen keys, so keep this check allocation-free.
    for (int i = 0; i < rules.size(); i++) {
      String rule = rules.get(i);
      if (rule == null || rule.length() > 134) return false;
      for (int j = 0; j < i; j++) if (rule.equals(rules.get(j))) return false;
    }
    return true;
  }

  /** One numeric tuple and four to fifteen decimal fields. Byte tuples need a four-byte anchor. */
  public static boolean tuple(List<String> rules, boolean bytes) {
    if (!distinct(rules, 5, 16)) return false;
    boolean found = false;
    for (String rule : rules) {
      TupleFields.Plan plan = rule.startsWith("[0-9]{") ? TupleFields.parse(rule) : null;
      if (plan != null) {
        if (found || (bytes && plan.length() < 4)) return false;
        found = true;
      } else if (FieldSets.parse(rule) == null) {
        return false;
      }
    }
    return found;
  }

  /** Decimal fields and suffix-anchored uppercase runs accepted by the byte run matcher. */
  public static boolean runs(List<String> rules) {
    if (!distinct(rules, 5, 16)) return false;
    for (String rule : rules) {
      if (rule.length() > 134) return false;
      int split = rule.indexOf("[A-Z]+");
      if (split < 0) {
        if (FieldSets.parse(rule) == null) return false;
        continue;
      }
      // Mirror ByteTupleFields.Single.encodeReverse's delimiter and anchor requirements.
      String left = FieldSets.literal(rule.substring(0, split));
      String right = FieldSets.literal(rule.substring(split + 6));
      if (left == null || right == null || right.length() < 4
          || upper(left.charAt(left.length() - 1)) || upper(right.charAt(0))) return false;
    }
    return true;
  }

  private static boolean upper(char c) {
    return c >= 'A' && c <= 'Z';
  }

  /** Four to eight fields accepted by the anchored byte matcher. */
  public static boolean anchored(List<String> rules) {
    if (!distinct(rules, 4, 8)) return false;
    char[] row = new char[36]; // One Anchors row. Only the success flag is needed.
    for (String rule : rules) {
      if (!Anchors.encode(rule, row, 0)) return false;
    }
    return true;
  }
}
