# Security Policy

## Supported versions

Security fixes target the newest stable release line on Maven Central
(currently `2.0.x`) as well as active `3.0.0` release candidates toward `3.0.x`.
Older `1.x` pre-release lines are not patched.

## Reporting a vulnerability

Please report suspected vulnerabilities privately via
[GitHub security advisories](https://github.com/la3lma/rmatch/security/advisories/new)
rather than public issues.

Relevant classes of problems for a regex library include pathological
pattern or input handling (denial of service through compile-time or
scan-time blowup) and any input that makes the matcher report incorrect
matches. rmatch's engine is automata-based and does not backtrack, and both
APIs enforce explicit compile-time and cache bounds—for example, counted
quantifiers are capped at 1,000, and `AsciiRuleSet` caps rule length (16,384
characters), group nesting (64), expanded atoms (100,000), and transition-cache
growth (32,768 rows / 1,048,576 cached references). Reports that pierce these
bounds are very welcome.

You should normally get a first response within a week.
