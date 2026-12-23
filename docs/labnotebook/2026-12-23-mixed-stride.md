# One short word among longer search terms

23 December 2026 · [Original block search and related work](2026-12-23-log-literals.md) · [Keyword experiment](2026-12-23-keywords.md)

Thunderbird has ten case-sensitive literal rules. One four-character rule, `ACPI`, limited every rule to three possible starts per lookup. Each of the nine others is at least six characters long. In the RE# comparison the adapter runs one fixed-string search per rule. Here we want to keep the shared scan and reduce how often it has to consult the table.

## Cover five starts with a pair

In a group starting at b, read the two UTF-16 units at b + 4 and b + 5. Every long word beginning at b through b + 4 contains both units. Its offset identifies the candidate start. For the short word use starts b + 1 through b + 5. The internal three alignments use both units. The outer two overlap just one. One row and one column in a 64 × 64 table represent the arbitrary neighbor, with both candidates present at their intersection. All entries still need exact verification. A cached single action can be called directly after a hit. Multiple actions retain the existing dispatch.

Check short start zero separately. A final partial group can leave one legal short start. If 256 candidate visits accumulate in a batch of at most 256 probes, finish with ordinary independent searches. The first unprocessed long start is the end of that batch. The short word has already covered one additional start. The visit budget includes last-character rejections. A common endpoint can trigger this fallback even without a full match.

Eligibility requires ASCII words, exactly one four-unit term, no five-unit term and all existing size and work checks. It uses no text, rule or platform names. The original pair layout and loop stay separate for all ordinary sets. Returning the common Java consumer interface allows ordinary sets to use the original class directly. A variant with two subclasses loaded additional classes and increased first-scan time.

## When the extra candidates cost too much

We added [four reproducible controls](data/2026-12-23-mixed-stride/controls.py). They pair one four-character word with longer literals in prose, log and source inputs, plus a repetitive input with a match at a fallback boundary. Without a guard the early Linux prose result rose from 571 to 945 µs. The last 40 scans rose from 510 to 648 µs. The short word was `time`. Its two common endpoints admitted many partial candidates.

Before building a table, check 256 evenly spaced probes per buffer. If more than one in eight admits an endpoint, keep the original three-start loop for that buffer. This heuristic changes cost only. Every reported match is still verified. The sample admitted zero endpoint probes in Thunderbird, 38 in the prose example, 256 in the synthetic repetition, 17 in source and three in the extra log input. Input changes can switch between paths. When both paths are used over the lifetime of one matcher it can retain two 4,096-slot tables. Neither table retains input.

In [six preliminary pairs per machine and input](data/2026-12-23-mixed-stride/guardctrl-windows.csv) against the guarded prototype, Linux prose returned to 573 µs versus 566 µs before and 684 µs for RE#. On Apple, the supplemental log input went from 444 to 486 µs early and from 325 to 231 µs over the final 40 scans. The early median still beat RE# at 603 µs. In those tables `kw` is the keyword baseline and `guard` is the prototype. The [unguarded results](data/2026-12-23-mixed-stride/mixedctrl-windows.csv) label the alternative `iso`. The 180-scan controls are separate from the 18-case survey.

## Why this combination?

[Recount the probes](data/2026-12-23-mixed-stride/counts.py) with `python3 counts.py /path/to/workdata`. The check reads the raw Thunderbird input with its original line endings and verifies the sorted match digest.

| Starts per probe | Probes | Bucket entries visited | Full checks including boundaries | Matched spans |
|---:|---:|---:|---:|---:|
| 3 | 108,397 | 6,168 | 6,168 | 2,621 |
| 4 | 81,297 | 6,248 | 2,737 | 2,621 |
| 5 | 65,038 | 7,052 | 2,985 | 2,621 |

The two endpoint cases admit more candidates. Testing the last unit before the full string comparison pays for some of those visits. Five starts reduce probes by 40%. In an [eight-process comparison](data/2026-12-23-mixed-stride/guardopts-windows.csv), Linux scans 81–120 cost 92 µs with two probes per iteration (`guard`), 180 µs with three (`g3`), 172 µs with four (`g4`) and 149 µs before. Four probes were faster on Apple at scans 4–12. Moving verification to a separate helper (`split2` and `split4`) delayed the Apple speedup. We therefore compared several windows.

We also [discarded a shared implementation](data/2026-12-23-mixed-stride/shared-loop.csv) that tested the mode within the batch loop. Over the last 100 of 12,000 scans, Apple BGL rose from 144 to 155 µs and HDFS from 124 to 149 µs. The selected version separates the loops when compiling the pattern set.

## Keeping the ordinary scanner unchanged

A first guarded build placed the new scanner inside the existing class. In a Linux HDFS control, the original and guarded builds took 81.5 and 86.6 µs over the final 8,000 scans. This persisted across [12 pairs](data/2026-12-23-mixed-stride/hdfscheck.csv) even though HDFS never selected the new algorithm. Moving the identical JARs to another benchmark directory made the difference disappear.

We ran [138 more JVM processes](data/2026-12-23-mixed-stride/hdfs-layout.csv), each performing 12,000 scans, with the same inputs, flags, JAR content per variant and driver. We randomized the order of name and version combinations within each of six rounds per series. In the original validation directory the slowdown appeared with two of three common filenames. In the screening directory all three names gave about 81.5 µs for both builds. The observations show sensitivity to launch conditions. They do not establish its cause.

The chosen implementation keeps the block scanner and its entry class byte-identical to the baseline. It selects a separate scanner after checking ordinary eligibility and finding a four-unit term. In the original directory the new prototype stayed within 0.1 µs of the baseline across three further matched names. The layout table calls the keyword baseline `kw`, the rejected nested version `selected` and this prototype `separate`. We used clean builds for the measurements below.

## Independent comparison

The baseline is `abf6cce9` and the tested change is `ff4d7c05`. The Apple and Linux builds produced the same JAR with SHA-256 `e637861b3259f91ef8a3dd3823f8cacda6e30e78c356db859834aab6363aff27`. The [short series](data/2026-12-23-mixed-stride/repeat.csv) uses 12 fresh processes per case, engine and machine and 120 scans per process. The [long series](data/2026-12-23-mixed-stride/long.csv) uses four independent processes and 12,000 scans each for both rmatch builds and RE#. Times below are µs per scan, taking the median in each window per process and then across processes. All ratios divide the named reference time by the new rmatch time. The harness rotates engine order and checks hit counts and sorted pattern IDs and UTF-16 spans.

| Host | Case | Scans 4–12 before | After | RE2/J | RE# | Scans 81–120 before → after | Last 100 before → after | Last 100 RE# |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Apple | thunderbird-events | 401.1 | 369.2 | 2666.0 | 367.2 | 251.2 → 147.5 | 232.7 → 124.6 | 304.0 |
| Apple | bgl-events | 386.7 | 385.2 | 2699.6 | 379.2 | 148.9 → 149.5 | 143.2 → 147.0 | 313.6 |
| Apple | hdfs-events | 340.6 | 332.9 | 2527.3 | 387.1 | 137.8 → 144.9 | 130.0 → 130.0 | 290.8 |
| Linux | thunderbird-events | 404.0 | 202.1 | 1189.3 | 292.9 | 149.1 → 89.1 | 172.9 → 71.9 | 91.8 |
| Linux | bgl-events | 243.8 | 237.8 | 1372.5 | 343.5 | 92.9 → 93.3 | 97.4 → 97.4 | 94.8 |
| Linux | hdfs-events | 209.1 | 207.6 | 1341.3 | 287.1 | 78.3 → 78.6 | 81.4 → 82.5 | 87.4 |

[Allocation samples](data/2026-12-23-mixed-stride/allocations.csv) show an extra 704 bytes once, on the first large Thunderbird scan. BGL and HDFS allocated the same amount as before. No log workload increased registration or subsequent scan allocation.

The machines were an Apple M2 Max and a Linux Ryzen 9 9950X3D. They used Temurin 21.0.13.1, G1, 512 MiB initial and 4 GiB maximum heap, RE2/J 1.8 and RE# 1.0.6 on .NET 10.0.11. Setup, first scan and whole-job measurements are in the linked tables. A lead in one window does not imply a lead immediately after startup.

In the 12-process series Apple Thunderbird's first scan rose from 4.18 to 4.47 ms. Including registration, a 12-scan job took 44.20 ms before and 44.17 ms after. RE# was two microseconds ahead in the early scan window. The benefit is clearer over longer jobs. Linux BGL was slightly behind RE# in the final 100 scans in both builds.

The usual harness gives the two builds different filenames. To check the remaining Linux HDFS difference, we ran [eight additional alternating pairs](data/2026-12-23-mixed-stride/samepath.csv) for HDFS and BGL. Both builds used the same temporary filename and classpath. Each run verified the selected JAR's digest and output. Over scans 4,001–12,000 HDFS took 82.46 µs before and 82.35 µs after. BGL took 98.20 and 97.50 µs. These controls are separate from the main series.
