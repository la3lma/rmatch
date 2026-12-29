# Java rmatch benchmark results, December 2026

This archive covers two earlier experiments. See the [benchmark site](https://la3lma.github.io/rmatch-performance-measurements/) for current results.
Both used the Java sources at [`714f3b39`](https://github.com/la3lma/rmatch/commit/714f3b393d7dfa125266a30c5aa2a431aa2a9a9a)
on Java 21. The two machines were an Apple M2 Max running macOS
(12 cores, up to 3.68 GHz) and an AMD Ryzen 9 9950X3D running Linux
(16 cores, 4.3 GHz base, up to 5.7 GHz).

## One worker on 18 workloads

[Single-worker timings](single-worker.csv) preserve the pooled results from
[PR #323](https://github.com/la3lma/rmatch/pull/323). In the
[benchmark data](https://la3lma.github.io/rmatch-performance-measurements/searches.csv),
select `change=323` and `series=pooled`. The column `after_ms` is `rmatch_ms`
in this snapshot. For each platform and phase, count the rows where
`rmatch_ms` is smaller than the comparison time. Each workload counts once.
Small differences can change across processes.

- `setup_plus_1` includes pattern setup and the first scan.
- `setup_plus_12` includes setup and all twelve scans.
- `early` is the median of process medians for scans 4–12. It excludes setup.
  The pooled JVM measurements used 3–47 processes per workload.

RE2/J 1.8 searches once per pattern. RE# 1.0.6 on .NET 10 groups compatible
alternatives on the two dictionaries. Both dictionaries come from the book
they search. On Linux, rmatch had a lower scan median than Hyperscan 5.4.2
on these two workloads. Hyperscan led the other 16. Hyperscan counts events
on UTF-8 bytes, while Java reports individual matches on decoded text.
Blank cells indicate unavailable measurements. See the
[workload fingerprints](https://la3lma.github.io/rmatch-performance-measurements/methods.csv)
and the [full method](https://la3lma.github.io/rmatch-performance-measurements/#methods).

## Replaying the July charts

The original [8 MiB](../exploratory-2026-07-12/max-throughput-8m.svg) and
[50 MiB](../exploratory-2026-07-12/max-throughput-50m.svg) charts used
rmatch 1.9.6. The July harness swept worker counts separately for each JVM
engine and case on Linux, then plotted the highest retained throughput.
Those charts include `java.util.regex`, which was only measured in July.

The [December replay](replay.csv) kept each case's July settings on both
machines. It used 1–5 workers for rmatch and 128–1,024 for RE2/J, with no
new tuning sweep. Each JVM result comes from one process on Temurin
21.0.13.1+2, with three warmup scans and nine timed scans. The Linux runs
used containers and the macOS runs were native. We measured the December
build on 24 December and reused the 23 December reference runs. These are
separate observations, so they cannot establish run-to-run stability.

| rmatch build | Lower scan median than RE2/J on macOS | Lower scan median than RE2/J on Linux |
| --- | ---: | ---: |
| 1.9.6 replay | 17/20 | 9/20 |
| Baseline with 2.0.0 implementation | 17/20 | 9/20 |
| December development build | 20/20 | 20/20 |

The [baseline](https://github.com/la3lma/rmatch/commit/ef9f313aa6f04419acdea43bc1117b95501aeab4)
has all 79 implementation class files byte-for-byte identical to the
[published 2.0.0 JAR](https://repo.maven.apache.org/maven2/no/rmz/rmatch/2.0.0/rmatch-2.0.0.jar).
The module descriptor differs. Relative to this baseline the geometric
mean of baseline time divided by development time was **7.34× on macOS**
and **7.20× on Linux**, weighting the 20 cases equally.

### Reading the replay data

The two families each use 1,000, 2,500, 5,000, 7,500 or 10,000 patterns
on 8 MiB and 50 MiB ASCII inputs. Diverse literals use 20 hexadecimal
characters followed by `_rm`. Mixed expressions start with a 12-character
hexadecimal marker followed by a literal, four digits, an alternation or
a repeated character class. The generator shuffles the matching strings
with seed `20260710` and spaces them evenly in a buffer filled with `~`.
This favors engines that can skip impossible match positions quickly.

We checked pattern and corpus hashes, pattern counts and match counts
against the original fixtures. The CSV records those checksums and counts
alongside the worker settings. JVM times are median milliseconds per scan,
excluding compilation and registration. Each ratio divides the comparison
time by the December rmatch time. For example, the [chart](replay.svg)
uses `re2j_ms / rmatch_ms`, rounded to one decimal place.

The saved Linux Hyperscan 5.4.2 result is the single-threaded mean throughput
reported by `hsbench` over nine block scans. To express a JVM median in
the same units, use `corpus_bytes × 0.008 / median_ms` for Mbit/s.
