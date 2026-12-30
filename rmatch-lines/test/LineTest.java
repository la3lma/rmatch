/*
 * Copyright 2026. Bjørn Remseth (rmz@rmz.no).
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.lines.LineMatcher;

/** Raw callback checks for the standalone line compiler. */
public final class LineTest {
  private record Span(long start, long end) {}

  private static void require(boolean condition) {
    if (!condition) throw new AssertionError();
  }

  private static void compare(String pattern) throws Exception {
    var want = new ArrayList<Span>();
    var got = new ArrayList<Span>();
    var plan =
        LineMatcher.compile(
            pattern,
            (buffer, start, end) -> {
              require(start < end && buffer.hasCharAt(start) && buffer.hasCharAt(end - 1));
              got.add(new Span(start, end));
            });
    // Ordinary dot matches LF. Spell out the gap used in the line dialect.
    try (var parent = RMatch.newSingleMatcher()) {
      parent.add(pattern.substring(4).replace(".", "[^\n]"), (b, s, e) -> want.add(new Span(s, e)));
      for (String text :
          List.of(
              "",
              "\n\n",
              "1\n1",
              "x11x\r\n\n100100\r",
              "1".repeat(7),
              "100\n1001\n00100\n100".repeat(5),
              "100".repeat(5),
              "100".repeat(6) + "\n1",
              "éáéáé\n😀ééééé\r\né\n",
              "\nábáéááá\u0000\n",
              "ababa\nabaaba",
              "zzzzzz\n1\n",
              "aa\naa\n",
              "\ud800ééééé\udc00",
              "11\n11\n",
              "")) {
        want.clear();
        got.clear();
        parent.match(RMatch.stringBuffer(text));
        want.sort(Comparator.comparingLong(Span::start));
        plan.match(text);
        if (!got.equals(want))
          throw new AssertionError(pattern + " expected " + want + " got " + got);
      }
    }
  }

  private static void semantics() {
    var lines = new ArrayList<String>();
    var words =
        LineMatcher.compile(
            "(?m)^.*(aba.*){2}$", (buffer, s, e) -> lines.add(buffer.getString(s, e)));
    words.match("ababa\naba\naba\nabaaba\r\n\nxaba-aba");
    require(lines.equals(List.of("abaaba\r", "xaba-aba")));
    var spans = new ArrayList<Span>();
    LineMatcher.compile("(?m)^.*[éá].*[éá].*$", (b, s, e) -> spans.add(new Span(s, e)))
        .match("é\ná\n😀áé\r\n\náá");
    require(spans.equals(List.of(new Span(4, 9), new Span(11, 13))));
    var many = LineMatcher.compile("(?m)^.*(a.*){1000}$", (b, s, e) -> spans.add(new Span(s, e)));
    many.match("a".repeat(999) + "\n" + "a".repeat(1000));
    require(spans.size() == 3 && spans.get(2).equals(new Span(1000, 2000)));
  }

  private static void recovery() {
    var stop = new IllegalStateException();
    var lines = new ArrayList<String>();
    var m =
        LineMatcher.compile(
            "(?m)^.*a.*$",
            (b, s, e) -> {
              lines.add(b.getString(s, e));
              if (lines.size() == 2) throw stop;
            });
    try {
      m.match("aa\na2\naaa");
      throw new AssertionError();
    } catch (IllegalStateException e) {
      require(stop.equals(e));
    }
    m.match("a");
    require(lines.equals(List.of("aa", "a2", "a")));
  }

  private static void invalid() {
    for (String p :
        List.of(
            "",
            "^.*1.*$",
            "(?m)^.*$",
            "(?m)^.*a$",
            "(?m)^.*a.*b.*$",
            "(?m)^.*(a.*){0}$",
            "(?m)^.*(a.*){1001}$",
            "(?m)^.*(a.*){9999999999999}$",
            "(?m)^.*(a.*){2,}$",
            "(?m)^.*(a.*){}$",
            "(?m)^.*(a.*){x}$",
            "(?m)^.*[a].*$",
            "(?m)^.*[aa].*$",
            "(?m)^.*[a-z].*$",
            "(?m)^.*[^x].*$",
            "(?m)^.*[a1].*[1a].*$",
            "(?m)^.*(.*){5}$",
            "(?m)^.*a|b.*$",
            "(?m)^.*a\nb.*$",
            "(?m)^.*.*a.*$",
            "(?m)^.*\\d.*$",
            "(?m)^.*😀.*$",
            "(?m)^.*a.*$x",
            "(?m)^.*(a.*){2}a.*$")) {
      try {
        LineMatcher.compile(p, (b, s, e) -> {});
        throw new AssertionError(p);
      } catch (IllegalArgumentException expected) {
        // Reject unsupported expressions at compile time.
      }
    }
  }

  public static void main(String[] args) throws Exception {
    for (String p :
        List.of(
            "1.*1.*",
            "1.*1.*1.*",
            "1.*1.*1.*1.*1.*",
            "(1.*){5}",
            "(100.*){5}",
            "é.*é.*é.*é.*é.*",
            "[éá].*[éá].*[éá].*[éá].*[éá].*",
            "(aba.*){2}",
            "([éá].*){2}",
            "(a.*){1}")) {
      compare("(?m)^.*" + p + "$");
    }
    semantics();
    recovery();
    invalid();
    System.out.println(
        "PASS line spans, token boundaries, UTF-16, limits, invalid syntax and recovery");
  }
}
