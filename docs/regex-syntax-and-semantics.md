# Regex syntax and semantics

This document defines the regular-expression language and match-reporting
behavior for [3.0.0-RC2](release-notes-3.0.0-RC2.md). The [API guide](api/README.md)
compares result types. RC2 introduces POSIX bracket names, two-digit hex
escapes, extended bracket unions and the ASCII record API. If upgrading
from [2.0.0](https://github.com/la3lma/rmatch/blob/rmatch-2.0.0/docs/regex-syntax-and-semantics.md),
also review the [RC1 character class changes](release-notes-3.0.0-RC1.md#check-your-character-classes).
The supported language differs from `java.util.regex`, PCRE and RE2. Patterns
outside this documented surface are unsupported even if a build accepts them.

## Supported syntax

| Construct | Syntax | Meaning |
|---|---|---|
| Literal | `abc` | The exact character sequence |
| Concatenation | `ab` | Match `a`, then `b` |
| Alternation | `a\|b` | Match either branch |
| Optional | `a?` | Zero or one `a` |
| Repetition | `a*`, `a+` | Zero-or-more or one-or-more |
| Counted repetition | `a{m}`, `a{m,n}`, `a{m,}` | Exact, bounded, or lower-bounded repetition |
| Grouping | `(ab)`, `(?:ab)` | Grouping without capture semantics |
| Any character | `.` | Any character, including newline |
| Character class | `[abc]`, `[a-z]` | One listed character or range member |
| Negated class | `[^abc]` | One character outside the class |
| Shorthand class | `\d`, `\w`, `\s` | ASCII digit, word, or whitespace character |
| Negated shorthand | `\D`, `\W`, `\S` | Complement of the corresponding shorthand |
| Line anchors | `^`, `$` | Start or end of a line as defined below |
| Word assertions | `\b`, `\B` | ASCII word boundary or non-boundary |
| Prefix flag | `(?i)` | Java single-`char` case mapping for the pattern |
| DOTALL prefix | `(?s)` | Accepted; `.` already matches newline |

`(?i)` and `(?s)` may be combined at the beginning, for example `(?is)a.b`.
Flags are prefix-only. Applications may express case-insensitivity without
rewriting pattern strings by passing `PatternFlag.CASE_INSENSITIVE` to
`Matcher.add`.

Counted repetition expands the compiled expression and is capped at 1,000.
Invalid or excessive bounds fail during pattern registration.

## Escapes and character rules

The supported escaped literals include `\\`, `\.`, `\*`, `\+`, `\?`, `\[`,
and `\(`. The control escapes `\n`, `\t`, `\r`, and `\f` are supported.
Use `\xHH` for a single character from U+0000 through U+00FF, with exactly
two ASCII hexadecimal digits. This also works as a range endpoint. Escaping
a slash, double quote or number sign gives the literal character. Unknown
escapes and a trailing backslash are errors.

Bracket expressions support the ASCII POSIX names `alnum`, `alpha`, `ascii`,
`blank`, `cntrl`, `digit`, `graph`, `lower`, `print`, `punct`, `space`,
`upper`, `word` and `xdigit`. Use both pairs of brackets, as in
`[[:alnum:]]{14}`. A class can be one member of a union such as
`[[:alpha:]_]`. A negated member such as `[:^digit:]` or `\S` contributes
its complement before the enclosing bracket is negated. For example,
`[[:^digit:]5]` accepts every non-digit and the digit 5. A named class
cannot serve as a range endpoint. Unknown or malformed names are errors.
Escape the inner opening bracket to request a literal `[:` inside a class.

Inside a character class, a leading or trailing hyphen is literal, including
after the negation marker in `[^-a]`. Use `\-` to request a literal hyphen
anywhere. An unescaped hyphen joins two single-character range endpoints.
A completed range or shorthand cannot supply the left endpoint of another
range, so `[a-z-]` and `[\d-]` both include a literal hyphen.

The shorthand and boundary definitions are intentionally ASCII-oriented:

- `\d` is `[0-9]`.
- `\w` is ASCII letters, digits, and underscore.
- `\s` is space, tab, newline, vertical tab, form feed, or carriage return.
- `\b` is a position where exactly one adjacent character is a `\w`
  character; `\B` is its complement.

Case-insensitive matching applies Java's single-`char` upper- and lower-case
mapping at compile time. It does not promise locale-sensitive or multi-code-
point Unicode folding. Unicode property classes are unsupported.

## Anchors

`^` and `$` are line anchors without requiring a separate multiline mode:

- `^` succeeds at position zero and immediately after `\n`.
- `$` succeeds at end of input and immediately before `\n`.

Anchors are semantic assertions and may appear inside groups and alternations.
Input-only anchors such as `\A`, `\z`, and `\Z` are not supported.

## Match selection

For each registered pattern and each input start position, rmatch reports the
longest match beginning at that position. Matches beginning at different
positions are all eligible, including overlapping and nested spans. For
example, `a+` against `aaa` reports `[0,3)`, `[1,3)`, and `[2,3)`.

Different registered patterns are independent. If both `a` and `ab` are
registered, each may report its own match beginning at the same position.
Registering distinct actions for one pattern keeps the actions distinct.

Callbacks receive half-open `[start, end)` offsets, matching
`String.substring(start, end)` and `Buffer.getString(start, end)`. Callback
ordering is unspecified. Partitioned matchers may call actions concurrently.

Pure zero-width patterns are not part of the reporting contract. Assertions
are supported when they constrain a match that consumes at least one
character.

## Deliberate exclusions

The following features are unsupported.

- capture groups and captured-substring extraction
- backreferences such as `\1`
- lookahead and lookbehind
- scoped or mid-pattern flags such as `a(?i)b`
- lazy and possessive quantifiers
- atomic groups
- Unicode property classes
- input-only anchors `\A`, `\z`, and `\Z`
- pure zero-width match reporting
- a non-DOTALL mode for `.`

Backreferences are non-regular and conflict with rmatch's finite-automaton
model. Other exclusions may be investigated later.

## Errors

`Matcher.add` throws `RegexpParserException` when a pattern is malformed or
uses unsupported syntax. The matcher remains available for registering a valid
pattern after such a failure. Applications generating large pattern sets
should report the rejected pattern together with the exception message.

## ASCII record presence

For static record files the [offline compiler](../rmatch-record-compiler/)
can rewrite a restricted set of outer positive and negative lookaheads and
lookbehinds before registration. This preserves rule IDs and presence only.
Both runtime parsers retain their existing grammars.

The opt-in `AsciiRuleSet` API compiles a list of
rules once. Each call to `matchingRules` searches one complete ASCII string
without LF. The caller supplies the record boundaries. CR is an ordinary
character. Non-ASCII input and LF cause `IllegalArgumentException`, even if
there are no active rules.

The result is a fresh `BitSet` of zero-based indices into the original list.
Identical expressions retain distinct indices. Strict `compile` throws
`RegexpParserException` on unsupported syntax. With `compileSupported`,
`disabledRules()` maps rejected source indices to reasons. A failure inside
the underlying compiler aborts construction in either mode. Calls on one
instance are serialized. Reuse the set across records, then close it.

When the previous answer can be discarded, reuse a caller-owned set. Each
successful call replaces all its bits, including on a miss. The rule set does
not retain it. Invalid input leaves the destination unchanged. Use separate
destinations for concurrent callers.

```java
BitSet hits = new BitSet();
for (String record : records) {
  rules.matchingRulesInto(record, hits);
  // Consume hits here. Clone it to keep a snapshot beyond the next call.
}
```

Use `matchingPairs(String[] records)` to scan independent records in one
call. It returns an immutable list of `AsciiRuleSet.RuleHit` values ordered
by zero-based record index and then original rule ID. Each rule appears
at most once per record. The caller retains the array and must leave it
unchanged during the call. A batch holds the lock for its entire duration.

The record matcher merges overlapping starts that reach the same automaton node.
It caches transitions across records, including the word and record boundaries
needed for assertions. The table grows on demand to 32,768 rows at most, with
a separate limit of 1,048,576 cached node references and output IDs. At either
limit the matcher continues to evaluate uncached subsets directly. These limits
apply to transition reuse only. Compiled rules and temporary working storage
also consume memory. Closing the rule set releases its reference to the cache.

The grammar is deliberately narrower than general RE2 syntax.

- Use ASCII literals, concatenation, nonempty alternatives, groups, classes,
  ranges, ASCII POSIX classes, and the ordinary repetition operators. A
  lazy suffix such as `+?` or `{2,4}?` changes match selection only. Named
  groups `(?P<name>...)` and `(?<name>...)` group expressions. Names must be
  unique. The result contains no captures, positions or match counts.
- Inline and scoped `i` and `s` flags can be enabled or disabled. Case
  folding is ASCII and takes place before negation. Dot covers every record
  character. The `s` flag therefore has no effect. The anchors `^` and `\A`
  denote record start, `$` and `\z` denote record end. Word boundaries
  use ASCII letters, digits and underscore.
- In this profile `\s` includes space, tab, LF, form feed and CR.
  `[[:space:]]` also includes vertical tab. Two-digit hex escapes must be
  in the ASCII range. Use a backslash for literal opening braces.
- Each successful branch must consume a character. Empty branches,
  potentially empty rules, empty character sets, backreferences,
  lookaround and possessive quantifiers are rejected. Repetition bounds
  are decimal integers up to 1,000 without leading zeros. A maximum of
  zero is unsupported. A rule may contain up to 16,384 ASCII characters,
  nest 64 groups and expand to 100,000 atom and group occurrences.
  These compilation limits do not bound the combined automaton cache.

The compiler translates the rules to the existing non-backtracking Java
automaton. For presence, if a prefix can unconditionally match the empty
string, any occurrence of the remainder is sufficient. The compiler can
therefore omit leading zero-minimum repetitions. It preserves them after
assertions and inside repeated groups, where removing them could change
the result. This transformation would be inappropriate for reporting
match starts or captures. Use the ordinary matcher for span reporting.

## Stability boundary

For stable releases, semantic-versioning compatibility covers the exported
`no.rmz.rmatch` API and the behavior documented here. Internal compiler,
automaton, prefilter, diagnostic, and implementation packages are not extension
contracts and may change between compatible releases.
