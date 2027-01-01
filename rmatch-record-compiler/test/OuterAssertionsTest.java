import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.regex.Pattern;
import no.rmz.rmatch.AsciiRuleSet;
import no.rmz.rmatch.AsciiRuleSet.RuleHit;

/** Plain Java differential checks. No -ea flag, Maven plugin or test framework required. */
public final class OuterAssertionsTest {
  public static void main(String[] args) throws Exception {
    golden();
    rejectUnsupported();
    tiny();
    check(
        "ambiguous ends",
        List.of("a+(?=a)", "a+(?!a)", "(?<!a)a+(?=a)", "(?<!AB)X", "X(?!.)"),
        List.of("a", "aa", "aaa", "baa", "X", "BX", "ABX", "X\r"));
    exhaustive();
    ascii();
    larger();
    System.out.println("PASS offline outer assertion checks");
  }

  private static void golden() {
    var in =
        List.of(
            "(?<=AB)X",
            "X(?=AB)",
            "X(?!AB)",
            "(?<!AB)X",
            "(?<!A)X(?!B)",
            "(?<=A)X(?=B)",
            "(?<!.)X(?!.)",
            "(?i:abc)",
            "[()?!<=]");
    equal(
        List.of(
            "ABX",
            "XAB",
            "X(?:$|[^A]|A(?:$|[^B]))",
            "(?:^|[^B]|(?:^|[^A])B)X",
            "(?:^|[^A])X(?:$|[^B])",
            "AXB",
            "^X$",
            "(?i:abc)",
            "[()?!<=]"),
        OuterAssertions.lower(in),
        "hand expansion");
  }

  private static void rejectUnsupported() {
    for (String s :
        List.of(
            "(?<=)A",
            "A(?!)",
            "A(?=B)C",
            "A(?<!B)C",
            "(?=A)B",
            "(?<=A)(?<=B)X",
            "X(?!B)(?=C)",
            "X(?=B)?",
            "X*(?=B)",
            "(?<=A)X|Y",
            "(?<!A+)B",
            "(?<!A|B)X",
            "X(?!A(?=B))",
            "X(?!^A)",
            "X(?=[A-Z&&B])",
            "X(?=[A-])",
            "X(?![B-A])",
            "X(?=[^\\x00-\\x7f])",
            "X(?!\\s)",
            "X(?!\\1)",
            "X(?!\\x80)",
            "X(?!\\xG0)",
            "X(?!\\xA",
            "X(?!\\",
            "X(?![A)",
            "X(?!é)",
            "X(?!" + "A".repeat(65) + ")",
            "A".repeat(16_385),
            "A".repeat(16_378) + "(?!A)",
            "X(?!" + "[\\x00-\\x2f\\x3a-\\x40\\x5b-\\x60\\x7b-\\x7d]".repeat(64) + ")")) {
      try {
        OuterAssertions.lower(List.of("B", s));
        throw new AssertionError("Unexpectedly accepted " + s);
      } catch (IllegalArgumentException expected) {
        if (!expected.getMessage().startsWith("Rule 1:")) throw expected;
      }
    }
  }

  private static void tiny() throws Exception {
    check(
        "tiny",
        List.of(
            "ERROR",
            "(?<=ERROR )503",
            "503(?![0-9])",
            "503(?![0-9])",
            "(?<![0-9])503(?= retry)",
            "ERROR 503",
            "(?i:timeout)",
            "503(?= retry)"),
        List.of("", "ERROR 503 retry", "503", "1503 retry", "5031", "TIMEOUT", "503\r"));
    check("empty", List.of(), List.of("", "\r", "no matches"));
    var lowered = OuterAssertions.lower(List.of("X(?!B)", "(", "(?<!A)X", "X(?!B)"));
    try (var rules = AsciiRuleSet.compileSupported(lowered)) {
      equal(java.util.Set.of(1), rules.disabledRules().keySet(), "disabled IDs");
      equal(
          List.of(new RuleHit(0, 0), new RuleHit(0, 2), new RuleHit(0, 3)),
          rules.matchingPairs(new String[] {"X"}),
          "sparse IDs");
    }
  }

  private static void exhaustive() throws Exception {
    var rules = new ArrayList<String>();
    var contexts = List.of("A", "AB", "[AB]", "[^A]B", ".", "A.B", "[A-C][^C]");
    var left = new ArrayList<>(List.of(""));
    var right = new ArrayList<>(List.of(""));
    for (String guard : contexts) {
      left.add("(?<=" + guard + ")");
      left.add("(?<!" + guard + ")");
      right.add("(?=" + guard + ")");
      right.add("(?!" + guard + ")");
    }
    for (String l : left) {
      for (String r : right) {
        rules.add(l + "X" + r);
        rules.add(l + "[AB]?X+[^A]*" + r);
      }
    }
    var records = new ArrayList<String>();
    words(records, "", 5);
    check("exhaustive", rules, records);
  }

  private static void words(List<String> records, String word, int left) {
    records.add(word);
    if (left > 0) {
      for (char c : "ABCX".toCharArray()) words(records, word + c, left - 1);
    }
  }

  private static void ascii() throws Exception {
    var rules = new ArrayList<String>();
    for (String guard :
        List.of(
            "[A-Za-z0-9]",
            "[^A-C]",
            ".",
            "\\.",
            "\\r",
            "\\t",
            "\\x00",
            "\\x7f",
            "\\(",
            "\\)",
            "\\\\",
            "\\?",
            "[\\]\\-\\^\\\\]",
            "[\\x00-\\x7f]",
            "[^\\x00-\\x7e]",
            "[\\x20-\\x5e]")) {
      rules.add("(?<=" + guard + ")X");
      rules.add("(?<!" + guard + ")X");
      rules.add("X(?=" + guard + ")");
      rules.add("X(?!" + guard + ")");
    }
    var records = new ArrayList<>(List.of("X", "", "X\r", "\rX", "XX"));
    for (char c = 0; c < 128; c++) {
      if (c != '\n') {
        records.add(c + "X");
        records.add("X" + c);
        records.add(c + "X" + c);
      }
    }
    check("ASCII", rules, records);
    String n = "A".repeat(64);
    check(
        "width64",
        List.of("(?<!" + n + ")X", "X(?!" + n + ")", "(?<=" + n + ")X(?=" + n + ")"),
        List.of("X", n + "X" + n, n.substring(1) + "X" + n.substring(1), n + "XB" + n));
  }

  // Synthetic control with 221 registrations. This is not the Gitleaks ruleset.
  private static void larger() throws Exception {
    var rules = new ArrayList<String>();
    var records = new ArrayList<>(List.of("", "unrelated", "SV:event-1000"));
    for (int i = 0; i < 220; i++) {
      String term = "event-" + (1000 + i);
      rules.add(
          switch (i % 5) {
            case 0 -> term;
            case 1 -> "(?<=SV:)" + term;
            case 2 -> "(?<![A-Z]:)" + term;
            case 3 -> term + "(?=[0-9])";
            default -> "(?<!X)" + term + "(?![0-9])";
          });
      records.add(term);
      records.add("SV:" + term + "3");
      records.add("X" + term + " " + term + " " + term);
    }
    rules.add(rules.get(4));
    check("mixed221", rules, records);
  }

  private static void check(String label, List<String> raw, List<String> records) throws Exception {
    var expected =
        raw.stream().map(r -> Pattern.compile(r, Pattern.DOTALL | Pattern.UNIX_LINES)).toList();
    var pairs = new ArrayList<RuleHit>();
    var destination = new BitSet();
    var rules = AsciiRuleSet.compile(OuterAssertions.lower(raw));
    try (rules) {
      for (int i = 0; i < records.size(); i++) {
        String record = records.get(i);
        var hits = new BitSet();
        for (int j = 0; j < expected.size(); j++) {
          if (expected.get(j).matcher(record).find()) {
            hits.set(j);
            pairs.add(new RuleHit(i, j));
          }
        }
        var fresh = rules.matchingRules(record);
        equal(hits, fresh, label + " fresh " + i);
        fresh.set(raw.size() + 10);
        destination.set(raw.size() + 11);
        rules.matchingRulesInto(record, destination);
        equal(hits, destination, label + " into " + i);
        equal(hits, rules.matchingRules(record), label + " repeat " + i);
        if (!fresh.get(raw.size() + 10)) throw new AssertionError("Result aliased");
      }
      var batch = rules.matchingPairs(records.toArray(String[]::new));
      equal(pairs, batch, label + " batch");
      fails(UnsupportedOperationException.class, () -> batch.add(new RuleHit(0, 0)));
      for (String invalid : new String[] {"\n", "X\n", "é", "X".repeat(1024) + "é", null}) {
        var type = invalid == null ? NullPointerException.class : IllegalArgumentException.class;
        destination.set(5000);
        var prior = (BitSet) destination.clone();
        fails(type, () -> rules.matchingRulesInto(invalid, destination));
        equal(prior, destination, label + " bad record changed destination");
        fails(type, () -> rules.matchingRules(invalid));
        fails(type, () -> rules.matchingPairs(new String[] {"X", invalid}));
      }
      equal(pairs, rules.matchingPairs(records.toArray(String[]::new)), label + " recovery");
    }
    rules.close();
    fails(IllegalStateException.class, () -> rules.matchingRules("X"));
    fails(IllegalStateException.class, () -> rules.matchingRulesInto("X", destination));
    fails(IllegalStateException.class, () -> rules.matchingPairs(new String[] {"X"}));
    System.out.printf(
        "%s %d rules x %d records = %d oracle decisions, %d pairs%n",
        label, raw.size(), records.size(), raw.size() * records.size(), pairs.size());
  }

  private static void equal(Object expected, Object actual, String label) {
    if (!expected.equals(actual)) {
      throw new AssertionError(label + " expected " + expected + " got " + actual);
    }
  }

  private static void fails(Class<?> type, Runnable call) {
    RuntimeException failure = null;
    try {
      call.run();
    } catch (RuntimeException ex) {
      failure = ex;
    }
    equal(true, type.isInstance(failure), "Expected " + type.getName() + ", got " + failure);
  }
}
