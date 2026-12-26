package no.rmz.rmatch.jni.structures;

import java.util.ArrayList;
import java.util.List;

/** Literal alternatives, or an ASCII identifier between disjoint delimiters. */
record Plan(String head, String tail, int first, int rest) {
  static final int STRIDE = 44;
  static final int LIMIT = 64;

  private static int category(char c) {
    if (c >= 'a' && c <= 'z') return 1;
    if (c >= 'A' && c <= 'Z') return 2;
    if (c >= '0' && c <= '9') return 4;
    return c == '_' ? 8 : 0;
  }

  private static String literal(String s) {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\') {
        if (++i == s.length() || ".()".indexOf(s.charAt(i)) < 0) return null;
        c = s.charAt(i);
      } else if (category(c) == 0 && " :=!".indexOf(c) < 0) return null;
      b.append(c);
    }
    return b.toString();
  }

  private static int mask(String s) {
    return switch (s) {
      case "[a-z_]" -> 9;
      case "[A-Z_]" -> 10;
      case "[A-Za-z]" -> 3;
      case "[A-Za-z_]" -> 11;
      case "[a-z0-9_]" -> 13;
      case "[A-Z0-9_]" -> 14;
      case "[A-Za-z0-9_]" -> 15;
      default -> 0;
    };
  }

  static List<Plan> parse(String s) {
    if (s == null || s.length() > 256) return null;
    int f = 0, r = 0, left = s.indexOf('[');
    String prefix = s, suffix = "";
    if (left >= 0) {
      int middle = s.indexOf(']', left) + 1;
      if (middle <= left || !s.startsWith("[", middle)) return null;
      int end = s.indexOf(']', middle) + 1;
      if (end <= middle || !s.startsWith("*", end)) return null;
      f = mask(s.substring(left, middle));
      r = mask(s.substring(middle, end));
      if (f == 0 || r == 0) return null;
      prefix = s.substring(0, left);
      String tail = s.substring(end + 1);
      if (prefix.endsWith("(") && !prefix.endsWith("\\(") && tail.startsWith(")")) {
        prefix = prefix.substring(0, prefix.length() - 1);
        tail = tail.substring(1);
      }
      suffix = literal(tail);
      if (suffix == null || suffix.isEmpty() || suffix.length() > 8
          || (category(suffix.charAt(0)) & r) != 0) return null;
    }
    List<String> heads = new ArrayList<>();
    int start = prefix.indexOf('(');
    if (start < 0 || (start > 0 && prefix.charAt(start - 1) == '\\')) {
      heads.add(literal(prefix));
    } else {
      int close = prefix.indexOf(')', start);
      if (close <= start) return null;
      String before = literal(prefix.substring(0, start));
      String group = prefix.substring(start + 1, close);
      if (before == null) return null;
      String after = prefix.substring(close + 1);
      if (after.equals("?")) {
        // If the shorter path matches the optional word as its identifier,
        // the next suffix character must preclude an identifier on the longer path.
        if (f == 0 || !group.endsWith(" ") || suffix.length() < 2 || suffix.charAt(0) != ' '
            || (category(suffix.charAt(1)) & f) != 0 || group.length() < 2) return null;
        for (int i = 0; i < group.length() - 1; i++) {
          if ((category(group.charAt(i)) & (i == 0 ? f : r)) == 0) return null;
        }
        heads.add(before);
        heads.add(before + group);
      } else {
        String following = literal(after);
        if (following == null) return null;
        for (String term : group.split("[|]", -1)) {
          String word = literal(term);
          if (word == null || word.isEmpty()) return null;
          String h = before + word + following;
          for (String existing : heads) {
            if (h.startsWith(existing) || existing.startsWith(h)) return null;
          }
          heads.add(h);
        }
      }
    }
    List<Plan> plans = new ArrayList<>();
    for (String head : heads) {
      if (head == null || head.isEmpty() || head.length() > 32 || (f == 0 && head.length() < 3)) return null;
      // A delimiter before a run prevents overlapping candidates for the same
      // prefix from repeatedly scanning an arbitrarily long identifier.
      if (r != 0 && (category(head.charAt(head.length() - 1)) & r) != 0) return null;
      plans.add(new Plan(head, suffix, f, r));
    }
    return plans;
  }

  void encode(char[] data, int slot) {
    int k = slot * STRIDE;
    data[k] = (char)head.length();
    data[k + 1] = (char)tail.length();
    data[k + 2] = (char)first;
    data[k + 3] = (char)rest;
    head.getChars(0, head.length(), data, k + 4);
    tail.getChars(0, tail.length(), data, k + 36);
  }

  int verify(String s, int at) {
    if (!s.startsWith(head, at)) return 0;
    int end = at + head.length();
    if (first == 0) return end;
    if (end == s.length() || (category(s.charAt(end)) & first) == 0) return 0;
    end++;
    while (end < s.length() && (category(s.charAt(end)) & rest) != 0) end++;
    return s.startsWith(tail, end) ? end + tail.length() : 0;
  }
}
