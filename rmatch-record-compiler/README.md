# Lookaround for static ASCII record rules

Use this optional build tool when you need to know **which rules matched a
record** and can prepare the rules before deployment. For example, detect a
503 after `ERROR ` unless a fourth digit follows it. The compiler writes an
ordinary rule file. Deploy that file with the same rmatch core JAR you already
use. Leave the compiler off the application classpath.

This tool is built from source on `main`. Neither `Matcher` nor `AsciiRuleSet`
accepts lookaround directly. If you need match positions, dynamic assertions,
captures or unrestricted Java expressions, see [using Java regexes alongside
rmatch](../README.md#keep-your-java-regexes).

## Try it

From a clean checkout at the repository root, with `JAVA_HOME` set to a JDK
21 or newer, run the following in a POSIX shell. Use the same version of
the core for validation and deployment.

```sh
./mvnw -pl rmatch -am package
export RMATCH_JAR=$(find "$PWD/rmatch/target" -maxdepth 1 -type f \
    -name 'rmatch-*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-tests.jar')
test -f "$RMATCH_JAR"
cd rmatch-record-compiler
sh build.sh
sh test.sh
work=$(mktemp -d)
printf '%s\n' '(?<=ERROR )503(?![0-9])' 'timeout(?= retry)' > "$work/source.txt"
"$JAVA_HOME/bin/java" -cp "build/record-compiler.jar:$RMATCH_JAR" \
    OuterAssertions "$work/source.txt" "$work/ordinary.txt"
cat "$work/ordinary.txt"
```

The two arguments are the input file and a **new** output file. Check the exit
status before packaging the result. A validation failure creates no output.
The tool refuses to overwrite an existing file.

Read the generated file in the application with the ordinary API. To run
the example from the same shell, start JShell in the output directory.

```sh
(cd "$work" && "$JAVA_HOME/bin/jshell" --class-path "$RMATCH_JAR")
```

```java
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import no.rmz.rmatch.AsciiRuleSet;

var patterns = Files.readAllLines(Path.of("ordinary.txt"), StandardCharsets.US_ASCII);
try (var rules = AsciiRuleSet.compile(patterns)) {
    System.out.println(rules.matchingRules("ERROR 503 timeout retry")); // {0, 1}
    System.out.println(rules.matchingRules("ERROR 5031"));              // {}
    System.out.println(rules.matchingRules("WARN 503"));                // {}
}
```

The same rules work with `matchingRulesInto` and `matchingPairs`. Line one is
rule ID 0. Duplicates keep their own IDs, even when two rules translate to
identical text. Keep the original file to map IDs back to expressions.

## What the compiler accepts

* Put one ASCII expression on each line, with LF or CRLF separators. The
  last newline is optional. Output uses LF. Spaces matter. Use `\r` for a
  literal carriage return. Blank lines are invalid, and there are no comment
  lines. An empty file represents an empty rule set.
* Ordinary [ASCII record rules](../docs/regex-syntax-and-semantics.md#ascii-record-presence)
  pass through unchanged. Every output rule must compile in strict mode.
* A guarded rule has an optional leading lookbehind, a consuming body and
  an optional trailing lookahead. Each assertion tests 1–64 ASCII positions.
  Use literals, dot, simple character classes and ranges such as `[^0-9]`,
  escaped punctuation, `\xHH` for ASCII, or `\t`, `\r`, `\n`, `\f`.
  Dot includes carriage return. A record can never contain LF.
* The body is a concatenation of those same atoms. A body atom can take
  `?`, `*` or `+`, but the whole body must consume at least one character.
  For example, `a+(?=a)` finds a hit in `aa`.
* Guarded rules exclude nested or interior assertions, alternation, groups,
  flags, anchors, counted repetition, class intersections, POSIX members
  and shorthand classes such as `\d`. Use `[0-9]` instead of `\d`.
  Escape a literal hyphen or bracket inside a class.
* The source and translated forms must each fit 16,384 ASCII characters.
  A long negative assertion can exceed this limit even at a legal width.
  Ordinary parser limits still apply. A rejected rule stops the build.

## Why this works for presence

| Condition | Input rule | Ordinary equivalent |
|---|---|---|
| Preceded by A | `(?<=A)X` | `AX` |
| Followed by A | `X(?=A)` | `XA` |
| No A immediately before | `(?<!A)X` | `(?:^\|[^A])X` |
| No AB immediately after | `X(?!AB)` | `X(?:$\|[^A]\|A(?:$\|[^B]))` |

A positive assertion can consume its required context because the result is
a yes/no answer for the whole record. A negative assertion succeeds at the
first missing or different character, working outward from the body. For
`X(?!AB)`, either X ends the record, the next character differs from A, or A
is followed by the end or a character other than B. These cases cover every
way the assertion can succeed. Lookbehind applies the same reasoning in
reverse. The two sides use disjoint context around the same body occurrence.

Consuming context can change the reported span. For `ERROR 503`, an ordinary
search for the expanded pattern covers all nine characters. A lookbehind
search for the digits alone would cover only the last three. **Never use this
rewrite to report offsets.**

Translation and strict validation cost time at build time. The generated rule
can require more states and more scan work than a simpler rule. At runtime
the application does exactly the work of the equivalent hand-written expansion.
