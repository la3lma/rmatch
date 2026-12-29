package no.rmz.rmatch.jni.structures;

import java.util.HashSet;
import java.util.List;

/** Check the full structure grammar without loading a native library or inspecting input. */
public final class StructureSupport {
  private StructureSupport() {}

  /** At least one identifier is required. Each expanded alternative consumes one plan slot. */
  public static boolean supports(List<String> rules) {
    if (rules == null || rules.isEmpty() || rules.size() > Plan.LIMIT) return false;
    var seen = new HashSet<String>();
    int slots = 0;
    boolean identifiers = false;
    for (String rule : rules) {
      if (rule == null || !seen.add(rule)) return false;
      List<Plan> plans = Plan.parse(rule);
      if (plans == null || slots + plans.size() > Plan.LIMIT) return false;
      slots += plans.size();
      for (Plan plan : plans) identifiers |= plan.first() != 0;
    }
    return identifiers;
  }
}
