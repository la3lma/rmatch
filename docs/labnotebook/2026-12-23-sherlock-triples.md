# Dense and absent three-character searches

23 December 2026 · Java 21 · Revised code `3681ee26` on top of the [log search](2026-12-23-log-literals.md)

Dense Sherlock gained 1.52× on Apple and 1.33× on agogo for scans 4–12 against the starting build. RE# still led both three-character searches. We kept the separate platform choices for misses and rejected a fast late result that cost too much on short searches.

## Why these two searches?

Both expressions are exact three-unit strings on the same 594,916 UTF-16 units of Sherlock Holmes. The trigger for changing strategy is observable in the text. The search for `the` has 7,218 matches. The search for `aei` has none. The old Apple filter left the dense case at position 240 and the absent case at position 594,912. This made them fundamentally different experiments.

RE# [recognizes a fixed expression](https://github.com/ieviev/resharp-dotnet/blob/c807df9e660a7d5273808485740c43f30da55a7f/src/Resharp/Optimizations.fs#L971-L993) and [uses ordinal string search](https://github.com/ieviev/resharp-dotnet/blob/c807df9e660a7d5273808485740c43f30da55a7f/src/Resharp/Regex.fs#L1173-L1190). The [.NET implementation](https://github.com/dotnet/runtime/blob/v10.0.11/src/libraries/System.Private.CoreLib/src/System/SpanHelpers.Char.cs#L14-L245) can compare two positions with vectors. We tried that filter in ordinary Java. For `the`, checking the middle letter alone leaves 28,301 candidates, the adjacent-pair scheme leaves 11,904 and the two endpoints leave just 8,807. Actual cost depends on how efficiently the CPU can reject the other starts.

## Screening results

The [pilot table](data/2026-12-23-sherlock-triples/pilots.csv) records 1,188 process runs. Exploratory builds replaced individual classes over the same base JAR. The first test below used four JVMs of 160 scans per variant. All times are µs per dense scan.

| Variant | Apple first | Apple 4–12 | Apple 121–160 | agogo first | agogo 4–12 | agogo 121–160 |
|---|---:|---:|---:|---:|---:|---:|
| previous (dorig) | 4,002.9 | 809.7 | 574.4 | 2,951.9 | 502.0 | 177.5 |
| cache callback (djdk) | 3,629.4 | 782.1 | 559.6 | 2,403.6 | 376.2 | 160.7 |
| also skip impossible overlaps (dskip) | 3,501.1 | 763.6 | 564.4 | 2,373.1 | 372.7 | 157.6 |
| middle letter (dcenter) | 4,149.4 | 725.9 | 484.7 | 2,992.6 | 506.9 | 313.9 |
| two endpoints (dends) | 10,774.5 | 1,114.2 | 1,098.5 | 7,875.8 | 162.3 | 140.3 |
| bounded pairs (dpairguard) | 7,583.8 | 377.5 | 329.5 | 5,317.2 | 194.4 | 150.8 |
| unbounded copied blocks (dblock) | 3,793.1 | 464.6 | 368.4 | 2,605.5 | 337.9 | 217.5 |

The endpoint test produced the fewest candidates. Its first scan cost more than twice the previous time on each machine. A bounded pair loop also looked promising on Apple after compilation but started at 7.58 ms. Reusing the 48-start blocks worked well on Apple, while using those same blocks on Linux hurt sustained performance. The separate callback control explains much of the Linux gain. In a further three-process test with 12,000 scans, agogo went from 154.7 µs per scan in the last 40 to 134.4 µs with the callback shortcut, and 130.6 µs with overlap-aware steps too.

## What changed

* The matcher freezes registrations before selecting the plan. Cache a single action on a standard term at that point. For multiple actions, keep the existing dispatch and ordering. The public callback receives a half-open span of three units.
* After a match of `abc` with different ends, the next possible start is three positions later. A one-unit shift requires all three units to be identical, and a two-unit shift requires the ends to be equal. The safe steps are therefore one for `aaa`, two for `aba`, three for `the`. These are the three possible periods of such a word, including its full length.
* The existing Apple filter samples for frequent initials and infrequent pairs. If it selects the pair scan and then hits many possible blocks, use JDK search to verify density. After four real matches in a run of fewer than 1,024 starts, reuse the existing 50-character scratch array to check 48 adjacent starts at a time. Reassess after at most 341 blocks (16,368 starts). This bounds the penalty when a short burst precedes a long sparse suffix. Other platforms use JDK search with the new step and callback handling.
* Each copied block has two lookahead units. It owns exactly 48 starts. The next block or JDK call begins at the first unprocessed start. The two adjacent candidates share a pair but each receives its own check, so overlapping matches survive the change of plan.

## The miss experiment we rejected

The [HotSpot trace](2026-12-23-hotspot.md) shows why the agogo miss suddenly gets much faster after about 5,000 calls. We tried dividing a short prefix into windows to reach optimized code earlier. Every window owns its own starts plus two lookahead units. The `k24` variant used 24 windows of 128 starts, followed by the remaining text. On agogo the 12,000-scan total dropped from 1,846 to 746 ms. However, scans 4–12 went from 291 to 305 µs against RE2/J at 286 µs. The Latin-only control rose from 344 to 428 µs early and from 45.2 to 54.5 ms over 120 scans. Another miss with a common middle character rose from 313 to 390 µs early. We rejected this approach.

The one-argument search control, partial pair and endpoint filters, alternatives with 8–64 large windows and other short-window sizes are in the pilot table. No JVM settings, per-text result caching or forced warmup are part of this change.


## Three problems that changed the implementation

We held the two changes on a branch. The intermediate triple implementation `7df1b09e` passed the exact-match tests and improved dense scans. The longer and wider controls exposed three issues.

1. **Loading a search class on unrelated requests.** A static eligibility check in TripleSearch required loading that class even when the pattern was ineligible. On agogo, the first Chinese subtitle scan rose from 1,345 to 1,486 µs against the original baseline, slower in all 16 pairs. The whitespace expression also paid a first-scan cost. We moved the check into the caller.
2. **An absent triple with identical pairs.** The Apple `aaa` control fell behind in all 16 sustained comparisons, 141.9 to 149.4 µs. We moved the scratch array back into the pair scan and removed a redundant alternative when the prefix and suffix are identical. The single-comparison trial reached 125.5 µs. Checking separate characters instead took 236.0 µs. See [Apple trials](data/2026-12-23-sherlock-triples/rebuild.csv), with `fwhole` restoring whole-string search, `flocal` restoring local allocation, `ftail` separating the tail, `fsame` testing one pair and `funit` testing individual units.
3. **Late Linux miss.** The intermediate code ran close to its predecessor at scans 81–120, then took 67.9 µs against 59.2 for the predecessor and 63.0 for RE2/J at scans 11,901–12,000. We restored the original `indexOf(word)` for the first search when the Apple filter is inactive. Repeated searches still use the offset overload. This keeps optimization of the first call independent of the overlap step.

### Did the scheduler cause the late miss?

Each value below is the median of the last 100 scans per fresh JVM, then the median across JVMs. The first row used ordinary scheduling on agogo. The other two rows used `taskset` only on the experiment's child processes. Each selected eight logical CPUs in a common L3 cache group. Restricting the available CPUs can also affect the JVM's worker counts. These rows are diagnostic controls.

| Allowed CPUs | JVMs per build | Original µs | Logs only µs | Intermediate µs | Skip pilot µs | RE2/J µs |
|---|---:|---:|---:|---:|---:|---:|
| Default | 8 | 59.58 | 58.20 | 67.87 | 58.07 | 57.09 |
| 0–7 | 4 | 60.90 | 61.02 | 70.21 | 59.83 | 58.89 |
| 8–15 | 4 | 58.63 | 58.31 | 68.05 | 58.01 | 57.15 |

The slowdown persisted on both groups. CPU placement alone cannot explain it. The earlier skip pilot uses the same overlap rule with a different calling method. The [individual measurements](data/2026-12-23-sherlock-triples/scheduling.csv) call the original `before`, logs only `logs`, the intermediate `after` and the skip pilot `dskip`. These results do not isolate an assembly instruction or a cache effect.

[Intermediate four-engine runs](data/2026-12-23-sherlock-triples/trial-measurements.csv) · [Intermediate binaries](data/2026-12-23-sherlock-triples/trial-binaries.sha256) · [Direct check against original main](data/2026-12-23-sherlock-triples/combined.csv) · [Supplementary controls](data/2026-12-23-sherlock-triples/extras.csv) · [Pooled intermediate measurements](data/2026-12-23-sherlock-triples/pooled.csv)

## Fresh builds and head-to-head checks

The before JAR here already includes the log change. Every ratio uses the after time as divisor, so above 1× favors the new rmatch. Each time is a median across fresh processes of within-process medians for the stated scans. We ran 12 processes per cell for the first table and three for the 12,000-scan check. See [all phases](data/2026-12-23-sherlock-triples/measurements.csv), including registration and full jobs.

| Host and case | Scans | Before µs | After µs | RE2/J µs | RE# µs | Before / After | RE2/J / After | RE# / After |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Apple · sherlock-dense | First | 3,863.0 | 3,847.0 | 11,858.7 | 2,132.9 | 1.00× | 3.08× | 0.55× |
| Apple · sherlock-dense | 4–12 | 791.1 | 524.0 | 2,390.7 | 249.4 | 1.51× | 4.56× | 0.48× |
| Apple · sherlock-dense | 81–120 | 566.7 | 391.4 | 1,464.0 | 241.9 | 1.45× | 3.74× | 0.62× |
| Apple · sherlock-miss | First | 3,266.4 | 3,260.9 | 4,084.8 | 1,588.9 | 1.00× | 1.25× | 0.49× |
| Apple · sherlock-miss | 4–12 | 221.0 | 218.2 | 398.8 | 62.9 | 1.01× | 1.83× | 0.29× |
| Apple · sherlock-miss | 81–120 | 144.9 | 144.3 | 385.0 | 62.8 | 1.00× | 2.67× | 0.44× |
| agogo · sherlock-dense | First | 2,985.8 | 2,396.3 | 8,766.6 | 1,912.5 | 1.25× | 3.66× | 0.80× |
| agogo · sherlock-dense | 4–12 | 499.6 | 374.3 | 1,447.8 | 160.3 | 1.33× | 3.87× | 0.43× |
| agogo · sherlock-dense | 81–120 | 185.3 | 162.5 | 736.1 | 129.3 | 1.14× | 4.53× | 0.80× |
| agogo · sherlock-miss | First | 2,937.0 | 2,742.9 | 3,289.0 | 1,425.7 | 1.07× | 1.20× | 0.52× |
| agogo · sherlock-miss | 4–12 | 287.5 | 286.8 | 288.6 | 60.7 | 1.00× | 1.01× | 0.21× |
| agogo · sherlock-miss | 81–120 | 280.4 | 279.3 | 282.8 | 60.6 | 1.00× | 1.01× | 0.22× |

| Host and case | Scans | Before µs | After µs | RE2/J µs | RE# µs | Before / After | RE2/J / After | RE# / After |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Apple · sherlock-dense | 11,901–12,000 | 579.1 | 421.8 | 1,455.9 | 200.9 | 1.37× | 3.45× | 0.48× |
| Apple · sherlock-miss | 11,901–12,000 | 148.0 | 151.2 | 415.6 | 59.4 | 0.98× | 2.75× | 0.39× |
| agogo · sherlock-dense | 11,901–12,000 | 155.2 | 135.5 | 747.9 | 58.5 | 1.15× | 5.52× | 0.43× |
| agogo · sherlock-miss | 11,901–12,000 | 63.7 | 55.9 | 57.0 | 14.3 | 1.14× | 1.02× | 0.26× |

## What happened at the second compilation?

In the agogo [compiler records](data/2026-12-23-sherlock-triples/traces.csv), `final` is the intermediate experiment and `revised` is the corrected version. With the intermediate offset call, the median around compilation of String.indexOf went from 276 to 57 µs around scan 5,230. When HotSpot compiled the outer scan around 5,412, the median went back up from 57 to 70 µs. Both compilations used the mixed-encoding intrinsic for the offset overload. In the revised build, the first search uses the whole-string overload. Around compilation of the outer scan, the median held at 57.7 to 57.6 µs. The records show when the change occurs. They cannot tell us which machine instruction caused it.

In eight independent direct checks on agogo, the last 100 scans took 58.30 µs for the original, 56.48 for the revision and 57.09 for RE2/J. The revision led RE2/J in six of eight pairs. The 12,000-scan job finished in 1.856 s versus 1.873 s for RE2/J. A 120-scan job still favored RE2/J because registration accounted for a larger share. The small late difference is not a reliable lead.

The [subtitle class records](data/2026-12-23-sherlock-triples/class-loading.csv) show that the revised build left TripleSearch unloaded on both machines. The first agogo subtitle scan returned to 1,339 µs against 1,342 on the original in the direct check. Later scans of either Sherlock case used the same measured allocations as before the triple change, 136 bytes on Apple and 16 bytes on agogo.

## How stable were the leads?

In the 18-case survey, rmatch led RE2/J at scans 4–12 on all 18 workloads on Apple and 17 on agogo. Both Java builds lost the agogo Sherlock miss in that three-process comparison. The revised process medians ranged from 288 to 507 µs. Pooling all 24 fresh processes per engine for the same window gave 289 µs for rmatch and 305 for RE2/J, bringing the pooled count to 18 on each machine. Only 13 of those 24 individual pairs favored rmatch on the agogo miss.

In the pooled early comparison, rmatch led RE# on 13 of 18 cases on Apple and 12 of 18 on agogo. The Apple BGL and Thunderbird ratios were just 1.022× and 1.012× in three processes. The earlier 12-process log experiment favored RE# on both. Treat these as close, particularly since the triple search does not handle either log set. Including registration and 12 scans, rmatch led RE# on all 18 on each machine.

No incumbent lead was lost in the pooled rows against the log-only build. The absolute times and rankings can change between runs. For example, on agogo the registration plus one Thunderbird field scan took 30.61 ms before, 30.56 ms after and 30.30 ms with RE2/J across 55 processes per engine. Both builds trailed RE2/J there. We also rechecked [Wuthering](data/2026-12-23-sherlock-triples/dictionary.csv) in 24 processes per Java build on agogo. Neither dictionary size showed a sustained loss of more than 0.3% at scans 81–120.

### The cost between measurement windows

The direct comparison against the starting version found a short Apple slowdown on Sherlock miss. In 16 fresh pairs, the median for scans 4–12 improved from 218.7 to 215.8 µs and scans 81–120 went from 143.0 to 143.8 µs. But the sum of the first 120 scans rose from 25.51 to 26.64 ms, slower in 15 pairs. Most of the difference fell between the windows, especially around scans 41–50. Including registration increased the median from 53.52 to 55.18 ms. Against the log-only version, the corresponding pooled 120-scan job medians were 56.17 and 55.85 ms, ahead of both competitors. These different comparisons are why we report both baselines.

On the synthetic Apple input `t-noisy`, the median at scans 81–120 rose from 68.4 to 87.7 µs. The difference recurred in longer runs but disappeared by scans 121–160. Total time for 1,200 scans was 88.51 versus 88.08 ms. This affects a particular range of reuse. Anyone who scans a buffer only this many times can pay the warmup cost.

We examined [additional Apple loop variants](data/2026-12-23-sherlock-triples/apple-warmup.csv). These are exploratory JVM comparisons with no registration in the totals. In `splitcheck` we changed where the repeated-pair branch runs. In `starts` we varied scratch placement, unrolling and block widths. In `nextcandidate` we isolated the search for a positive block. In `scanloop` we moved the loop or changed the tail handling. In `region` we bounded that search to groups of 4–128 blocks. The 128-block version cut the first 120 miss scans from 25.85 to 24.44 ms but raised scans 4–12 from 216 to 240 µs and scans 81–120 from 144 to 160 µs. We kept the simpler 48-start loop. The extra versions were discarded.

## Against the starting version

The separate [direct comparison](data/2026-12-23-sherlock-triples/against-main.csv) uses the original main (`c0b5b51f`) and the corrected build. It covers 16 processes per build for Sherlock and adjacent controls, 12 for the logs, eight for each legacy control and eight 12,000-scan agogo miss runs per Java engine. The ratios divide the original time by the revised time.

| Host and case | First | Scans 4–12 | Scans 81–120 | Setup + 120 |
|---|---:|---:|---:|---:|
| Apple · bgl-events | 1.70× | 2.41× | 5.47× | 2.41× |
| Apple · hdfs-events | 1.94× | 2.74× | 5.61× | 2.33× |
| Apple · thunderbird-events | 1.73× | 4.44× | 4.85× | 3.04× |
| Apple · sherlock-dense | 1.00× | 1.52× | 1.42× | 1.21× |
| Apple · sherlock-miss | 0.99× | 1.01× | 0.99× | 0.97× |
| Apple · subtitles-zh | 1.07× | 0.99× | 0.98× | 0.99× |
| Apple · issue-keywords | 1.01× | 0.97× | 0.99× | 1.00× |
| Apple · slice-keywords | 1.02× | 0.96× | 1.03× | 1.03× |
| Apple · thunderbird-fields | 1.00× | 1.00× | 0.99× | 0.99× |
| Apple · t-aaa | 1.06× | 1.16× | 1.12× | 1.03× |
| agogo · bgl-events | 2.04× | 1.69× | 1.91× | 1.40× |
| agogo · hdfs-events | 1.96× | 1.61× | 2.26× | 1.38× |
| agogo · thunderbird-events | 1.87× | 1.19× | 1.22× | 1.48× |
| agogo · sherlock-dense | 1.22× | 1.33× | 1.14× | 1.11× |
| agogo · sherlock-miss | 1.09× | 1.00× | 1.00× | 1.00× |
| agogo · subtitles-zh | 1.00× | 1.00× | 0.98× | 1.00× |
| agogo · issue-keywords | 1.00× | 1.02× | 1.00× | 1.01× |
| agogo · slice-keywords | 0.96× | 1.09× | 1.00× | 1.01× |
| agogo · thunderbird-fields | 0.98× | 1.09× | 1.00× | 1.00× |
| agogo · t-aaa | 1.09× | 1.01× | 1.00× | 1.00× |

The table uses the original baseline for these ratios. The full 18-case measurements above isolate the change to triples with the log search already present.

## Reproduction and interpretation

Both stages used Temurin 21.0.13.1 with G1, 512 MiB initial and 4 GiB maximum heap, the same RE2/J 1.8 and RE# 1.0.6 adapters and the same input files on Apple M2 Max and Ryzen 9 9950X3D. The RE# runtime was .NET 10.0.11. One fresh process registered the rules with a single worker and scanned one pre-decoded text repeatedly. The driver checked the count on every timed scan and replayed a full sorted digest of rule IDs and half-open UTF-16 spans outside timing. Sorting permits cross-rule ordering differences. The dense oracle also checks callback order and abort recovery.

The 18-case survey runs all four engines in rotated order in three independent processes per workload on each host. The four-engine follow-ups cover 12 × 120 for the two Sherlock cases, 6 × 120 for both keywords, the subtitle and both Sherlock cases, 16 × 24 for the subtitle, Sherlock whitespace and Thunderbird fields, then 3 × 12,000 for both Sherlock cases. We also ran 36 × 12 for Thunderbird fields and 12 × 12 with the two Java builds alone for Rust identifiers, Sherlock casing and the two Wuthering sizes. This makes 1,584 four-engine process runs and 192 additional startup controls for the revised build comparison. Each table uses only equivalent scan windows. Registration is included in job time. Preparing a new JVM and decoding the file are excluded.

The [common windows](data/2026-12-23-sherlock-triples/common-windows.csv) combine process summaries from the final four-engine runs whenever the same phase exists. A 12-scan JVM and a 12,000-scan JVM each contribute exactly one median for scans 4–12. The late comparison uses only 12,000-scan JVMs. Counts of wins refer to medians, and a lead of a few percent can change in an independent run.

On each host, the Java 27 offline module build and verification reported 401 tests, three skipped, zero failures and zero errors. The resulting JARs were identical. The [dense oracle](data/2026-12-23-sherlock-triples/DenseSafety.java) checked 1,451,246 callbacks with 352 complete scans and 320 abort/retry cases per build. The automated checks include overlapping matches across the block, burst and final-input boundaries, duplicate actions, multiple actions, Unicode aliases, reuse and rejection of unsupported search shapes.

### Reproducing the RE# plan inspection

The [standalone C# probe at the experiment revision](https://github.com/la3lma/rmatch/blob/e03eab634161462e42e2bf3bc747645e9f891c1b/docs/labnotebook/data/2026-12-23-sherlock-triples/InspectPlans.cs) runs outside the timed processes. We used RE# 1.0.6 with HighThroughputDefaults. For each of the eight workloads, the probe reads the rule ID and expression in the first two columns of patterns.tsv, escapes underscores in the same way as the timed adapter, and constructs one expression per rule. It reads `matcher.utf16Optimizations.MatchOverride` from the compiled expression. When `IsValueSome` is true it records the runtime type of `Value`. Otherwise it records `no-override`. These are internal fields and can change between releases.

Of 162 registrations, 160 reported `FixedLengthString`. Only the HDFS terms of 22 and 27 UTF-16 units had no override. A selected plan tells us which search strategy the engine chose. It cannot establish which instructions the JIT emitted.

[Input and event digests](data/2026-12-23-sherlock-triples/inputs.csv) · [Control inputs](data/2026-12-23-sherlock-triples/controls.csv) · [Binaries](data/2026-12-23-sherlock-triples/binaries.sha256) · [Allocation counters](data/2026-12-23-sherlock-triples/allocations.csv) · [All 162 plans](data/2026-12-23-sherlock-triples/resharp-plans.csv) · [Candidate counting script](data/2026-12-23-sherlock-triples/probe_counts.py)
