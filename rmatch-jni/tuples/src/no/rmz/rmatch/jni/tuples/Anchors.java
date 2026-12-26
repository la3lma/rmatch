package no.rmz.rmatch.jni.tuples;

/** Conservative compiler for bounded ASCII fields with an optional delimited run. */
final class Anchors {
  private static final int ROW = 36, FIRST = 3;
  private static final char DIGIT = 128, HEX_U = 129, HEX = 130, UPPER = 131;

  private Anchors() {}

  static boolean accepts(int token, int value) {
    boolean digit = value >= '0' && value <= '9';
    boolean upper = value >= 'A' && value <= 'F';
    return switch (token) {
      case DIGIT -> digit;
      case HEX_U -> digit || upper;
      case HEX -> digit || upper || value >= 'a' && value <= 'f';
      case UPPER -> value >= 'A' && value <= 'Z';
      default -> false;
    };
  }

  private static char category(String body) {
    return switch (body) {
      case "0-9" -> DIGIT;
      case "0-9A-F" -> HEX_U;
      case "0-9a-fA-F" -> HEX;
      case "A-Z" -> UPPER;
      case " " -> ' ';
      default -> body.length() == 2 && capital(body.charAt(0)) && capital(body.charAt(1))
          ? (char)(0x8000 | body.charAt(0) << 7 | body.charAt(1)) : 0;
    };
  }

  private static boolean capital(char c) { return 'A' <= c && c <= 'Z'; }

  static boolean encode(String s, char[] dest, int at) {
    if (s == null || s.length() > 256) return false;
    int n = 0, run = -1;
    for (int i = 0; i < s.length();) {
      char token = s.charAt(i++);
      if (token == '[') {
        int close = s.indexOf(']', i);
        if (close < 0 || (token = category(s.substring(i, close))) == 0) return false;
        i = close + 1;
      } else if (token == '\\' && i < s.length()) {
        char c = s.charAt(i++);
        if (c != 'r' && c != '.') return false;
        token = c == 'r' ? '\r' : c;
      } else if (!(capital(token) || token >= 'a' && token <= 'z' ||
          token >= '0' && token <= '9' || " _-:/".indexOf(token) >= 0)) return false;
      int copies = 1;
      if (i < s.length() && s.charAt(i) == '{') {
        if (token < 128 || i + 2 >= s.length() || s.charAt(i+2) != '}') return false;
        copies = s.charAt(i+1) - '0';
        if (copies < 1 || copies > 9) return false;
        i += 3;
      } else if (i < s.length() && s.charAt(i) == '+') {
        if (run >= 0 || token < DIGIT || token > UPPER || n < 4) return false;
        run = n;
        ++i;
      }
      if (n + copies > 32) return false;
      while (copies-- > 0) dest[at + FIRST + n++] = token;
    }
    if (n < 4) return false;
    if (run >= 0) {
      if (run != n-2) return false;
      char tail = dest[at + FIRST + n-1];
      if (tail >= 128 || accepts(dest[at + FIRST + run], tail)) return false;
      dest[at + 35] = 1;
    }
    dest[at] = (char)n;
    return true;
  }

  private static int anchor(char[] p, int i) {
    int end = p[i] - 2 * p[i+35];
    int offset = 0, best = -1;
    for (int j = 0; j <= end - 4; ++j) {
      int score = 0;
      for (int k = 0; k < 4; ++k) if (p[i+FIRST+j+k] < 128) score++;
      if (score > best) { offset = j; best = score; }
    }
    return offset;
  }

  private static int shared(char[] p, int i, int j) {
    int n = 0;
    while (n < Math.min(p[i], p[j]) &&
        p[i+FIRST+p[i]-1-n] == p[j+FIRST+p[j]-1-n]) ++n;
    return n;
  }

  // Once grouped, a suffix must remain valid for every previous member.
  static void group(char[] p) {
    boolean[] grouped = new boolean[p.length / ROW];
    for (int i = 0; i < p.length; i += ROW) {
      p[i+2] = (char)(i / ROW);
      p[i+1] = (char)anchor(p, i);
      if (p[i+35] != 0) continue;
      for (int j = 0; j < i; j += ROW) {
        int id = j / ROW;
        if (p[j+35] != 0 || p[j+2] != id) continue;
        int common = shared(p, i, j);
        int length = grouped[id] ? p[j]-p[j+1] : common;
        if (length < 4 || common < length) continue;
        p[j+1] = (char)(p[j]-length);
        p[i+1] = (char)(p[i]-length);
        p[i+2] = (char)id;
        grouped[id] = true;
        break;
      }
    }
  }
}
