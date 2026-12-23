# Calling one action after an exact block match

23 December 2026 · [Shared block search](2026-12-23-log-literals.md) · [Mixed-length search](2026-12-23-mixed-stride.md)

A BGL pass finds 3,734 matches. Each used the general action dispatcher even for a term with one callback. The keyword and mixed-length paths already cache a sole action. For ordinary block search, cache it when building the offset table after registration freezes. Keep the candidate check small. After exact verification, an entry helper calls the single action with an exclusive end or delegates to the existing dispatcher with an inclusive end. The hash, stride, search budget, fallback and callback order are unchanged. Multiple actions and other implementations still use the dispatcher.

BGL and HDFS time dropped **19.9–25.3%** in scans 4–12, **5.1–7.2%** in scans 81–120 and **8.0–11.3%** in the final 100 of 12,000. For a job including registration and 12 scans the reduction was **1.8–4.2%**. These ranges cover the four workload and CPU combinations.

## What changed in the experiment

The first attempt put both branches in the candidate loop. It was fast on Apple but unreliable on Linux HDFS. In a new eight-process screen its Linux HDFS median was 401.9 µs, versus 208.5 µs before. Wrapping the fallback in a callback at registration also gave a 401.6 µs outlier. The selected helper (emit) stayed between 153.8 and 160.0 µs in that sample. Other trials calculated the exclusive end once (shortemit), passed it to the helper (call), or moved verification too (match). We favored the simple helper with the narrow observed range. See [screening results](data/2026-12-23-block-callbacks/candidates.csv). Every trial used the same inputs and checked the same spans.

Five separate instrumented Linux HDFS runs put C2 compilation of the candidate check around scans 9–19 for the original attempt and 6–10 for the helper design. The helper itself compiled around scans 11–30, yet those five medians were already 157–169 µs. That makes the shape of the earlier code relevant. Timing alone cannot attribute the gain to one JIT decision. Instrumented runs are excluded from the scores.

## Timings

Microseconds per scan. The arrows show the parent build and the tested build. Each value is the median of the specified within-process medians. The first two reference columns use scans 4–12. The rightmost column uses the final 100. All ratios in the accompanying data divide by the tested build.

| Platform | Input | 4–12 | RE2/J | RE# | 81–120 | 11,901–12,000 | RE# late |
|---|---|---:|---:|---:|---:|---:|---:|
| Apple | BGL | 378.9 → 296.5 | 2581.2 | 380.8 | 148.1 → 137.5 | 142.4 → 127.2 | 312.2 |
| Apple | HDFS | 320.5 → 256.6 | 2435.4 | 374.4 | 134.8 → 127.4 | 126.4 → 112.1 | 282.3 |
| Linux | BGL | 235.2 → 176.8 | 1376.0 | 342.4 | 95.0 → 89.5 | 97.1 → 89.3 | 91.0 |
| Linux | HDFS | 209.9 → 156.7 | 1289.0 | 287.5 | 78.5 → 74.4 | 81.4 → 74.7 | 87.6 |

For each row, rmatch beat main at 447dec1c, RE2/J and RE# in all 31 paired measurements of scans 4–12. The first scan improved by 4.7–7.2%. The 12,000-scan jobs including registration improved by 6.0–7.7%.

## Regression checks

No paired median that beat a reference fell behind it on an individual workload and phase in the main comparison. Both machines led RE2/J on 18 of 18 early medians and RE# on 15 of 18. Both led RE2/J on 15 and RE# on 18 with registration and 12 scans. Apple BGL now leads RE# clearly. The paired parent also edged ahead on BGL in this run. Apple Thunderbird events was a tie in the earlier published data and remains very close at 357.5 versus 361.8 µs. Linux Sherlock miss was 284.0 versus 285.7 µs for RE2/J, with 19 of 27 pairs ahead. The remaining early RE# losses on both machines are Sherlock dense, Sherlock miss and Chinese subtitles.

The older three-pair results put Linux Thunderbird fields just ahead of RE2/J for registration plus one scan. It now trails on both builds, at 30.72 ms before, 30.59 ms after and 30.41 ms for RE2/J. This case uses the unchanged field search. The paired 95% interval for RE2/J divided by the new build spans 0.981–1.004. Do not count on that one-scan win. Smaller shifts on unchanged paths include 1.7% slower Apple slice keywords at scans 81–120 and 2.5% slower Linux Thunderbird fields on the first scan. Apple Thunderbird events showed a 4.9% slower 12-scan job in the four long runs, which did not recur across the larger short-run sample. The 12,000-scan job was within 0.5% on both CPUs.

The three-process survey showed large early swings in both directions on unchanged search paths. In the [16 extra pairs](data/2026-12-23-block-callbacks/noise.csv) Linux Wuthering 1k reversed direction. Individual process medians clustered around 0.51 and 0.70 ms on both builds. We ran [32 more pairs through scan 120](data/2026-12-23-block-callbacks/dictionary.csv) on both dictionaries. Across [all 51 pairs](data/2026-12-23-block-callbacks/pooled-check.csv) early Linux Rust identifiers and Wuthering 1k were 2.6% and 4.8% slower. Their full jobs through 12 differed by less than 1.1% and through 120 by less than 0.9%. Their scans 81–120 were within 0.2%. Both select the unchanged packed dictionary. We saw no sustained slowdown comparable to the early swings.


[Four-engine comparisons](data/2026-12-23-block-callbacks/paired.csv) · [Scores by phase](data/2026-12-23-block-callbacks/score.csv) · [Long runs](data/2026-12-23-block-callbacks/long.csv) · [Two-build repeats](data/2026-12-23-block-callbacks/noise.csv) · [Sensitivity to process pairs](data/2026-12-23-block-callbacks/uncertainty.csv)

### Additional workloads

These four cases sit outside the 18. The log uses bursty service events. Prose searches six present and six absent words in Sherlock. Dense includes nested hits around a batch boundary and trips the visit budget. Short has a common four-unit outlier that routes the mixed search back through the ordinary scanner. See [control timings](data/2026-12-23-block-callbacks/controls.csv).

| Platform | Control | 4–12 | RE2/J | RE# | 81–120 |
|---|---|---:|---:|---:|---:|
| Apple | dense | 586.1 → 585.2 | 3022.6 | 412.3 | 300.0 → 303.5 |
| Apple | log | 289.9 → 218.9 | 2376.7 | 318.1 | 125.9 → 106.9 |
| Apple | prose | 772.0 → 753.4 | 2884.2 | 669.6 | 487.4 → 467.5 |
| Apple | short | 470.4 → 394.5 | 1828.2 | 266.5 | 150.0 → 144.6 |
| Linux | dense | 413.7 → 432.4 | 2501.1 | 304.2 | 117.9 → 116.3 |
| Linux | log | 190.0 → 140.9 | 1724.3 | 258.9 | 67.4 → 62.3 |
| Linux | prose | 514.5 → 457.0 | 2247.5 | 544.2 | 340.9 → 360.9 |
| Linux | short | 280.2 → 218.4 | 1565.0 | 199.4 | 93.3 → 88.4 |

The two slower Linux windows reproduced on a separate [eight-pair run of 1,200 scans](data/2026-12-23-block-callbacks/extra.csv) with the parent, tested build, shortemit and RE#. Dense fallback took 427.8 versus 409.0 µs early. Prose took 353.9 versus 341.7 µs at scans 81–120, after improving from 508.8 to 454.1 µs early. The final 100 were within 0.3% of the parent in both Linux cases, and the complete jobs were within 0.6%. The alternative helper reduced the differences on these controls but still slowed the dense early window. Neither window cost an existing reference lead. These are real local tradeoffs on additional controls. The results do not imply a speedup for every literal set.

## Reproduction notes

Apple M2 Max and Linux Ryzen 9 9950X3D. One worker with Temurin 21.0.13.1, G1, 512 MiB initial and 4 GiB maximum heap. RE2/J 1.8 and RE# 1.0.6 in high-throughput mode on .NET 10.0.11. The reference adapter uses the existing grouped dictionary and overlap checks. Each process checks counts and replays sorted rule IDs and half-open UTF-16 spans. Job times include registration, exclude process launch and decoding, and charge every intervening scan. Build order rotates and reverses.

On each platform the full survey used three fresh processes per engine and case with 12 scans each. The three event workloads added twelve with 120 scans and sixteen with 24. The two keyword cases, two Sherlock triples and Chinese subtitles added eight with 120. Thunderbird events and fields added 16 with 24 scans. Sherlock miss, Chinese subtitles and slice keywords added 16 with 120. Two-build comparisons repeated four noisy cases with 16 pairs of 12 scans, then two dictionaries with another 32 pairs of 120 scans. These stay outside the reference scores. Each additional control used ten processes of 120 scans. The separate sustained comparison used four processes per build and RE# with 12,000 scans on each event workload. Paired bootstrap intervals use 5,000 resamples of whole process pairs. They show sensitivity to the measured sample and do not account for drift between runs.

Both systems built the same library bytes from ebee0dce. Only BlockLiteralSearch and its Entry changed. The Maven run reported 412 tests with three skipped and zero failures on each platform. The log oracle checked 737,977 callbacks, 35 generic-buffer scans and 65 abort/retry cases per build on each. Two new unit tests cover multiple and duplicate actions, nested hits across fallback, exceptions and matcher reuse. All three event cases showed equal calling-thread allocation for setup, first use and repeated scans in three fresh processes per build and machine. The fourth matcher in each process used 16 bytes per repeated scan on average. See [calling-thread allocations](data/2026-12-23-block-callbacks/allocations.csv). These measurements do not determine peak process memory.
