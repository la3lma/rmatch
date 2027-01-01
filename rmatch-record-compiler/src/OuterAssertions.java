/* Copyright 2027 Bjørn Remseth. Licensed under the Apache License, Version 2.0. */
import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.List;
import no.rmz.rmatch.AsciiRuleSet;
import no.rmz.rmatch.RegexpParserException;

/** Build-time translation for rule presence in complete, LF-free ASCII records. */
final class OuterAssertions {
  private static final int MAX_SOURCE = 16_384;
  private static final int MAX_WIDTH = 64;
  private final String source;
  private int pos;

  private OuterAssertions(String source) {
    this.source = source;
  }

  public static void main(String[] args) {
    try {
      if (args.length != 2)
        throw new IllegalArgumentException("Usage: OuterAssertions INPUT OUTPUT");
      compile(Path.of(args[0]), Path.of(args[1]));
    } catch (IOException | RegexpParserException | IllegalArgumentException ex) {
      System.err.println("Record compiler: " + ex.getMessage());
      System.exit(1);
    }
  }

  static void compile(Path input, Path output) throws IOException, RegexpParserException {
    List<String> rules = lower(readRules(input));
    // The ordinary grammar owns the final decision, including its expansion limits.
    // Never silently drop an invalid rule or change the numbering of later rules.
    try (AsciiRuleSet checked = AsciiRuleSet.compile(rules)) {
      if (!checked.disabledRules().isEmpty())
        throw new AssertionError("Strict compilation skipped rules");
    }
    String text = rules.isEmpty() ? "" : String.join("\n", rules) + "\n";
    Files.writeString(output, text, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
  }

  private static List<String> readRules(Path input) throws IOException {
    // readAllLines would silently split a literal CR and renumber subsequent rules.
    var rules = new ArrayList<String>();
    var line = new StringBuilder();
    try (var in = new BufferedInputStream(Files.newInputStream(input))) {
      for (int c; (c = in.read()) != -1; ) {
        if (c == '\r') {
          c = in.read();
          if (c != '\n')
            throw new IllegalArgumentException("Rule " + rules.size() + ": bare CR, use \\r");
        }
        if (c == '\n') {
          rules.add(line.toString());
          line.setLength(0);
        } else {
          if (c >= 128 || line.length() >= MAX_SOURCE)
            throw new IllegalArgumentException(
                "Rule " + rules.size() + ": expected ASCII, at most " + MAX_SOURCE + " characters");
          line.append((char) c);
        }
      }
    }
    if (!line.isEmpty()) rules.add(line.toString());
    return rules;
  }

  static List<String> lower(List<String> source) {
    var out = new ArrayList<String>(source.size());
    for (String rule : source) {
      try {
        out.add(new OuterAssertions(rule).translate());
      } catch (IllegalArgumentException ex) {
        throw new IllegalArgumentException("Rule " + out.size() + ": " + ex.getMessage(), ex);
      }
    }
    return List.copyOf(out);
  }

  // Ignore quoted punctuation and group-like text in ordinary bracket expressions.
  private boolean hasGuard() {
    for (int i = 0; i < source.length(); i++) {
      char ch = source.charAt(i);
      if (ch == '\\') {
        i++;
      } else if (ch == '[') {
        i = endOfClass(i + 1);
      } else if (ch == '('
          && (source.startsWith("(?=", i)
              || source.startsWith("(?!", i)
              || source.startsWith("(?<=", i)
              || source.startsWith("(?<!", i))) {
        return true;
      }
    }
    return false;
  }

  // Skip the optional negation, a literal leading ']' and complete POSIX members.
  // Leave malformed ordinary classes to AsciiRuleSet.compile.
  private int endOfClass(int start) {
    int i = start;
    if (source.startsWith("^", i)) i++;
    if (source.startsWith("]", i)) i++;
    while (i < source.length() && source.charAt(i) != ']') {
      if (source.startsWith("[:", i)) {
        int end = source.indexOf(":]", i + 2);
        if (end < 0) return source.length();
        i = end + 2;
      } else {
        i += source.charAt(i) == '\\' ? 2 : 1;
      }
    }
    return i;
  }

  private String translate() {
    if (source.length() > MAX_SOURCE || source.chars().anyMatch(c -> c >= 128)) {
      throw error("Expected ASCII, at most " + MAX_SOURCE + " units");
    }
    if (!hasGuard()) return source; // Stock compiler owns the unextended grammar.
    String before = guard(true);
    String body = body();
    String after = guard(false);
    if (pos != source.length()) throw error("Unsupported or interior assertion");
    String result = before + body + after;
    if (result.length() > MAX_SOURCE) throw error("Expanded rule too long");
    return result;
  }

  private String body() {
    int start = pos;
    boolean consumes = false;
    while (pos < source.length() && source.charAt(pos) != '(') {
      atom();
      if (!take("*") && !take("?")) {
        take("+");
        consumes = true;
      }
    }
    if (!consumes) throw error("Expected a nonnullable body");
    return source.substring(start, pos);
  }

  private String guard(boolean behind) {
    boolean negative = take(behind ? "(?<!" : "(?!");
    if (!negative && !take(behind ? "(?<=" : "(?=")) return "";
    int start = pos;
    var atoms = new ArrayList<Atom>();
    while (!take(")")) {
      if (atoms.size() >= MAX_WIDTH) throw error("Guard wider than " + MAX_WIDTH);
      atoms.add(atom());
    }
    if (atoms.isEmpty()) throw error("Empty guard");
    if (!negative) return source.substring(start, pos - 1);

    return negativeWitness(atoms, behind);
  }

  private static String negativeWitness(List<Atom> atoms, boolean behind) {
    // From the body outward a negative succeeds at the first missing or unequal
    // position. Build from the far end inward so the nearest test is outermost.
    String witness = "";
    for (int i = 0; i < atoms.size(); i++) {
      Atom a = atoms.get(behind ? i : atoms.size() - 1 - i);
      String edge = behind ? "^" : "$";
      String miss = a.mismatch();
      if (miss.isEmpty() && witness.isEmpty()) {
        witness = edge;
      } else {
        String next = behind ? witness + a.text() : a.text() + witness;
        witness =
            "(?:"
                + edge
                + (miss.isEmpty() ? "" : "|" + miss)
                + (witness.isEmpty() ? "" : "|" + next)
                + ")";
      }
    }
    return witness;
  }

  private record Atom(String text, String mismatch) {}

  // One ASCII position. Restrict escaped syntax to the shared Java/record subset.
  private Atom atom() {
    int start = pos;
    if (take(".")) return new Atom(".", "");
    if (!take("[")) {
      int c = character(false);
      return new Atom(source.substring(start, pos), "[^" + member(c) + "]");
    }
    BitSet members = readClass();
    return new Atom(source.substring(start, pos), mismatchClass(members));
  }

  private BitSet readClass() {
    boolean negated = take("^");
    BitSet members = new BitSet(128);
    do {
      if (source.startsWith("&&", pos)) throw error("Class intersection");
      int lo = character(true);
      int hi = take("-") ? character(true) : lo;
      if (hi < lo) throw error("Reversed class range");
      members.set(lo, hi + 1);
    } while (!take("]"));
    if (negated) members.flip(0, 128);
    if (members.isEmpty()) throw error("Empty class");
    return members;
  }

  private static String mismatchClass(BitSet members) {
    if (members.cardinality() == 128) return "";
    boolean shortPositive = members.cardinality() > 64;
    if (shortPositive) members.flip(0, 128);
    StringBuilder miss = new StringBuilder(shortPositive ? "[" : "[^");
    for (int c = members.nextSetBit(0); c >= 0; c = members.nextSetBit(c + 1)) {
      miss.append(member(c));
    }
    return miss.append("]").toString();
  }

  private static String member(int c) {
    return Character.isLetterOrDigit(c)
        ? String.valueOf((char) c)
        : "\\x" + HexFormat.of().toHexDigits((byte) c);
  }

  private int character(boolean bracket) {
    if (take("\\")) {
      if (take("x")) {
        int hi = Character.digit(read(), 16);
        int lo = Character.digit(read(), 16);
        if (hi < 0 || hi > 7 || lo < 0) throw error("Bad ASCII hex escape");
        return hi * 16 + lo;
      }
      char escaped = read();
      return switch (escaped) {
        case 'r' -> '\r';
        case 't' -> '\t';
        case 'n' -> '\n';
        case 'f' -> '\f';
        default -> {
          if (Character.isLetterOrDigit(escaped)) throw error("Unsupported escape");
          yield escaped;
        }
      };
    }
    char c = read();
    if ((bracket ? "[]-" : "^$|?*+()[]{}").indexOf(c) >= 0) {
      throw error("Unsupported metacharacter '" + c + "'");
    }
    return c;
  }

  private boolean take(String s) {
    if (!source.startsWith(s, pos)) return false;
    pos += s.length();
    return true;
  }

  private char read() {
    if (pos == source.length()) throw error("Unexpected end");
    return source.charAt(pos++);
  }

  private IllegalArgumentException error(String message) {
    return new IllegalArgumentException(message + " at offset " + pos);
  }
}
