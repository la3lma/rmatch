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
import no.rmz.rmatch.Action;
import no.rmz.rmatch.Matcher;
import no.rmz.rmatch.RMatch;
import no.rmz.rmatch.suffix.SuffixMatcher;

/** Differential checks include every overlapping start before any reduction. */
public final class SuffixTest {
  private record Span(long start, long end) {}

  private static void require(boolean condition) {
    if (!condition) throw new AssertionError();
  }

  private static void compare(String expression) throws Exception {
    var expected = new ArrayList<Span>();
    var received = new ArrayList<Span>();
    Action sink =
        (buf, start, end) -> {
          require(start < end && buf.hasCharAt(start) && buf.hasCharAt(end - 1));
          received.add(new Span(start, end));
        };
    var plan = SuffixMatcher.compile(expression, sink);
    try (Matcher ordinary = RMatch.newSingleMatcher()) {
      ordinary.add(expression, (buf, start, end) -> expected.add(new Span(start, end)));
      for (var text :
          List.of(
              "",
              "A",
              "a",
              "x",
              "aaxaa",
              "aaxbxx",
              "xabaaba",
              "aaabba",
              "AAaAA",
              "Å=B\r\n9",
              "AB:0==9",
              "AA\u0000A\uffffA",
              "x\ud83d\ude42x",
              "a\nb\na\n",
              "axbca0xx",
              "AA",
              "")) {
        expected.clear();
        received.clear();
        ordinary.match(RMatch.stringBuffer(text));
        expected.sort(Comparator.comparingLong(Span::start));
        plan.match(text);
        if (!expected.equals(received)) {
          throw new AssertionError(
              expression + " on " + text + " expected " + expected + " got " + received);
        }
      }
    }
  }

  private static void recovery() {
    RuntimeException stop = new IllegalStateException("stop");
    var result = new ArrayList<String>();
    var matcher =
        SuffixMatcher.compile(
            ".*a.*b|x",
            (buf, start, end) -> {
              result.add(buf.getString(start, end));
              if (result.size() == 2) throw stop;
            });
    try {
      matcher.match("xxabx");
      throw new AssertionError();
    } catch (RuntimeException failure) {
      // The sentinel inherits Object.equals, so a replacement or wrapper fails this check.
      require(stop.equals(failure) && result.equals(List.of("xxab", "xab")));
    }
    matcher.match("xxb");
    require(result.equals(List.of("xxab", "xab", "x", "x")));
  }

  private static void scaling() {
    int[] count = {0};
    int n = 100_000;
    var matcher =
        SuffixMatcher.compile(
            ".*[^A-Z]|[A-Z]",
            (buf, start, end) -> {
              require(start == count[0]++ && end == (buf.hasCharAt(n) ? n + 1L : start + 1));
            });
    String text = "A".repeat(n);
    matcher.match(text);
    require(count[0] == n);
    count[0] = 0;
    matcher.match(text + "!");
    require(count[0] == n + 1);
  }

  private static void supportedExpressions() throws Exception {
    for (String expression :
        List.of(
            ".*[^A-Z]|[A-Z]",
            ".*a|a",
            ".*a.*b|x",
            "x|.*a.*b",
            ".*a.*a|[a-z]",
            ".*a.*b.*[c-z]|[^0-9]",
            ".*[A-Z0-9_]|[A-Z]",
            ".*[abc]|[b]",
            ".*[^x]|[^a-z]",
            ".*=|:",
            ".* |/",
            ".*[A-Z].*[0-9]|[A-Za-z0-9_]")) {
      compare(expression);
    }
  }

  private static void unsupportedExpressions() {
    for (var unsupported :
        List.of(
            "",
            "x",
            ".*",
            ".*a|",
            "|.*a",
            ".*a|x|y",
            ".*a|xy",
            ".*a|x*",
            ".*a.*|x",
            ".*.*a|b",
            ".*ab|x",
            ".*[Z-A]|x",
            " .*a|b",
            ".*[]|x",
            ".*[^]|x",
            ".*[a-|b",
            ".*[a-]|b",
            ".*[a\\d]|b",
            ".*.|A",
            "(?i).*a|b",
            ".*a|^",
            ".*é|x",
            ".*\\d|a",
            ".*a|b$")) {
      try {
        SuffixMatcher.compile(unsupported, (b, s, e) -> {});
        throw new AssertionError(unsupported);
      } catch (IllegalArgumentException expected) {
        // The optional grammar must never guess at the meaning of another expression.
      }
    }
  }

  public static void main(String[] args) throws Exception {
    supportedExpressions();
    unsupportedExpressions();
    recovery();
    scaling();
    System.out.println(
        "PASS suffix overlaps, ties, UTF-16, reuse, invalid expressions, abort and long inputs");
  }
}
