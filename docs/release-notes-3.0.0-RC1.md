# rmatch 3.0.0-RC1 release notes

This first release candidate for rmatch 3.0 focuses on repeated searches over
large inputs. It changes how the matcher searches for literals and regex
prefixes, reduces memory retention, and fixes character classes containing
hyphens. **Check those classes when upgrading from 2.0.0.** Some patterns
can produce different matches or fail at registration.

## Trying the candidate

Use `no.rmz:rmatch:3.0.0-RC1` with Java 21 or newer. Applications using the
exported `no.rmz.rmatch` API can keep their existing calls. The module name
and public signatures are unchanged from 2.0.0. The library has no
third-party runtime dependencies and needs no special JVM options.
The experimental UTF-16 array matcher and Vector API code stay in the
unpublished `rmatch-tester` project.

## Check your character classes

The examples below use regex syntax. In a Java string literal, double each
backslash.

| Pattern | Behavior in this candidate |
| --- | --- |
| `[-a]` or `[a-]` | Matches a hyphen or an `a`. |
| `[^a-]` | Excludes both `a` and the hyphen. |
| `[a-z-]` or `[\d-]` | Includes a literal hyphen alongside the range or shorthand. |
| `[\t-\r]` | Uses the escaped characters as the range endpoints. |
| `[a-\d]` | Throws `RegexpParserException` during registration. A range needs a single character at each end. |

If you meant `a`, a hyphen or a digit in the last example, write
`[a\-\d]` (Java source `"[a\\-\\d]"`). Review negated classes in particular.
For example, a rule using `[^A-Z0-9_-]` as a delimiter should now skip
hyphens inside identifiers.

The [matching rules](regex-syntax-and-semantics.md) still select the longest
match per pattern at each start position, including overlaps. Callback
offsets are half-open UTF-16 ranges. Callback order remains unspecified.

## Search and memory improvements

- For string-backed inputs, the matcher can select specialized searches for
  short literals, Unicode terms, keyword sets and large word dictionaries.
  For eligible regular expressions, it can skip to a required prefix and
  resume matching from the corresponding automaton state.
- Automaton nodes stay local to their matcher. The engine releases pending
  matches after a scan aborts and clears per-input prefilter candidates
  after each scan. Wide automaton states share work when evaluating line
  and word boundaries.

To evaluate the upgrade, compare registration plus the first scan separately
from later scans using a reused matcher. The
[December measurements](benchmark-plots/december-2026/README.md) cover a
development build on macOS and Linux. They show how results vary with the
patterns, input and number of scans.

Please [report unexpected results](https://github.com/la3lma/rmatch/issues)
with your Java version, the smallest pattern set and input that reproduce the
problem, and the expected and actual match offsets.
