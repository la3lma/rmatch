# Small literal sets on large buffers

23 December 2026 · Experiment starting at `c0b5b51f` · Java 21 · Apple Silicon and Linux x86-64

The new block scan improved all six log medians at scans 4–12 and 81–120. The biggest early gain was 3.77× on Apple Thunderbird. On agogo, RE# regained the lead on BGL after many more scans. See the [companion study on JVM warmup](2026-12-23-hotspot.md).

## Question

The 18-case survey showed eight early losses to RE#. All eight involved exact strings. In a separate plan inspection using the same RE# assemblies, 160 of 162 rules selected the fixed-string override. The two exceptions were the 22- and 27-unit HDFS words. RE# 1.0.6 [recognizes the complete literal](https://github.com/ieviev/resharp-dotnet/blob/c807df9e660a7d5273808485740c43f30da55a7f/src/Resharp/Optimizations.fs#L971-L993) and [uses ordinal search](https://github.com/ieviev/resharp-dotnet/blob/c807df9e660a7d5273808485740c43f30da55a7f/src/Resharp/Regex.fs#L1173-L1190). [The .NET 10.0.11 implementation](https://github.com/dotnet/runtime/blob/v10.0.11/src/libraries/System.Private.CoreLib/src/System/SpanHelpers.Char.cs#L14-L245) can filter candidates with two vector comparisons. The exact instructions selected on these machines were not traced.

The log workloads have ten rules each. Both the RE# adapter and the old Java path searched once per rule. The Rust keyword sets already shared a Java scan, and that advantage became evident after warmup. Could we share a scan on smaller sets too, while keeping the existing keyword path and overlapping callbacks?

## Reading and design

1. Sun Wu and Udi Manber, [A Fast Algorithm for Multi-Pattern Searching](https://cs.arizona.edu/sites/default/files/TR94-17.pdf), University of Arizona TR 94-17, May 1994. The shortest prefix common **in length** to all words bounds a safe shift. A suffix block that cannot occur in any aligned prefix can eliminate multiple starts. Combining hash buckets requires taking the minimum safe shift. A zero shift calls for verification.
2. C. Charras, T. Lecroq and J. D. Pehoushek, *A Very Fast String Matching Algorithm for Small Alphabets and Long Patterns*, 1998. See the authors’ descriptions of [Skip Search](https://www-igm.univ-mlv.fr/~lecroq/string/node31.html) and [Alpha Skip Search](https://www-igm.univ-mlv.fr/~lecroq/string/node33.html). A probe at a fixed interval recovers possible starts from positions within the pattern. We found this connection while tracing the literature for the fixed-stride experiment.

We first simulated the variable-shift strategy with 4,096 pair buckets. It reproduced 9,147 exact rule and span events with relatively few probes. The fixed-stride alternative indexes **every** pair offset in the selected prefix of each word. A bucket stores the rule and its offset. A collision adds work but cannot remove a match. The fixed stride makes the next address independent of the result of the current lookup. This may help explain the timings. We did not measure hardware stalls.

| Case | UTF-16 units | Shortest | Hits | Variable probes | Variable verifications | Fixed probes | Fixed verifications |
|---|---:|---:|---:|---:|---:|---:|---:|
| BGL | 317,150 | 9 | 3,734 | 50,214 | 6,899 | 39,643 | 10,852 |
| HDFS | 287,848 | 10 | 2,792 | 41,217 | 6,637 | 31,983 | 11,649 |
| Thunderbird | 325,192 | 4 | 2,621 | 112,959 | 3,736 | 108,397 | 6,168 |

### Coverage argument

Let s be the smaller of 11 and the shortest length minus one. For a group of s possible starts beginning at b, the pair starting at b+s−1 lies inside every matching word. A match starting at b+j puts that pair at offset s−1−j in its word. The bucket contains that offset exactly once for the rule. The full word still has to match at the reconstructed start.

For example, with four-unit words, starts 0, 1 and 2 all cover positions 2 and 3. One lookup gives candidate words for those three starts. The next lookup handles starts 3, 4 and 5. This argument also covers overlapping words, repeated pairs and the last partial group. A start at or beyond text length minus s lacks enough room. No input is recoded or normalized.

## Experiments

Pilot times in µs per scan over scans 201–240. Three fresh processes per engine on each host. Baseline and external engines ran in an adjacent batch. These exploratory builds preceded the final dense fallback and table allocation changes.

| Host and case | Main | Wu–Manber | Every pair | Fixed pair | Fixed triple | RE2/J | RE# |
|---|---:|---:|---:|---:|---:|---:|---:|
| Apple · bgl | 839.4 | 326.1 | 575.1 | 141.7 | 150.6 | 2,173.5 | 401.0 |
| Apple · hdfs | 780.8 | 314.8 | 516.3 | 147.1 | 128.6 | 1,897.3 | 401.5 |
| Apple · thunderbird | 1,234.4 | 691.9 | 533.3 | 214.0 | 313.5 | 2,041.3 | 389.5 |
| agogo · bgl | 175.0 | 187.7 | 341.4 | 80.2 | 84.7 | 1,065.3 | 329.9 |
| agogo · hdfs | 157.1 | 153.0 | 328.0 | 68.0 | 64.7 | 898.9 | 272.8 |
| agogo · thunderbird | 181.2 | 393.6 | 319.3 | 131.6 | 246.2 | 680.9 | 278.2 |

* The one-pair-per-position control and three-character probes both struggled on short words. The variable-shift trial helped Apple, but on Linux its late Thunderbird median rose from about 181 to 394 µs. We rejected it.
* A first fixed-stride version improved warmed scans but raised Linux Thunderbird scans 4–12 from about 481 to 830 µs. We tried batch sizes, different table sizes and hashes, and moving verification out of the outer loop. The small per-probe method helped early scans. A trial that used different build and lookup hashes produced zero of 2,621 expected hits and was rejected before scoring. The corrected variant is `inlinefix`.
* The 4,096-slot table balanced collisions and lookup cost. The selected implementation uses 256 probes per batch. It applies to 3–31 previously validated ASCII literals of length at least four where term count times stride is at least 30. Those cutoffs are heuristics. Strings below 65,536 UTF-16 units, generic buffers and the existing 32+ term index keep their old search paths.
* Commit `60676ccb` allocated an index at matcher configuration and tolerated two unsuccessful checks per probe. Review found two missed controls. A matcher seeing only short buffers would pay for an unused table, and two words ending in `aa` could keep it busy indefinitely on a long run of `a`. Commit `af1f4cdc` builds the table only for the first eligible large string and falls back at 256 checks per batch. The three measured workloads peaked at 132, 128 and 118 checks respectively. The fallback starts at the first unprocessed position and retains overlapping starts.

## Confirmation on the revised code

Each comparison divides the other time by the new time. Above 1× favors the candidate. We take the median within each process and then across fresh processes. The first table uses 12 processes per host, engine and case.

| Host and case | Scans | Before µs | After µs | RE2/J µs | RE# µs | Before / After | RE2/J / After | RE# / After |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Apple · bgl | 4–12 | 992.5 | 396.4 | 2,837.0 | 383.0 | 2.50× | 7.16× | 0.97× |
| Apple · bgl | 81–120 | 848.9 | 155.6 | 2,164.6 | 376.7 | 5.45× | 13.91× | 2.42× |
| Apple · hdfs | 4–12 | 901.1 | 341.7 | 2,512.5 | 385.6 | 2.64× | 7.35× | 1.13× |
| Apple · hdfs | 81–120 | 777.6 | 139.4 | 1,903.2 | 372.5 | 5.58× | 13.65× | 2.67× |
| Apple · thunderbird | 4–12 | 1,647.6 | 437.0 | 2,586.0 | 378.4 | 3.77× | 5.92× | 0.87× |
| Apple · thunderbird | 81–120 | 1,229.3 | 251.2 | 2,024.0 | 356.9 | 4.89× | 8.06× | 1.42× |
| agogo · bgl | 4–12 | 394.7 | 237.6 | 1,380.0 | 342.1 | 1.66× | 5.81× | 1.44× |
| agogo · bgl | 81–120 | 176.7 | 92.8 | 1,070.3 | 321.6 | 1.90× | 11.53× | 3.46× |
| agogo · hdfs | 4–12 | 329.0 | 208.0 | 1,298.1 | 288.3 | 1.58× | 6.24× | 1.39× |
| agogo · hdfs | 81–120 | 177.1 | 78.2 | 929.1 | 274.8 | 2.26× | 11.88× | 3.51× |
| agogo · thunderbird | 4–12 | 481.9 | 399.2 | 1,282.6 | 293.6 | 1.21× | 3.21× | 0.74× |
| agogo · thunderbird | 81–120 | 182.0 | 148.8 | 707.5 | 279.1 | 1.22× | 4.75× | 1.88× |

The long runs use three processes per engine and host. These numbers can differ from the 120-scan results as either VM compiles additional code.

| Host and case | Scans | Before µs | After µs | RE2/J µs | RE# µs | Before / After | RE2/J / After | RE# / After |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Apple · bgl | 11,901–12,000 | 831.3 | 147.2 | 2,104.2 | 323.8 | 5.65× | 14.29× | 2.20× |
| Apple · hdfs | 11,901–12,000 | 764.8 | 139.3 | 1,868.1 | 287.1 | 5.49× | 13.41× | 2.06× |
| Apple · thunderbird | 11,901–12,000 | 1,224.3 | 232.1 | 1,993.5 | 308.5 | 5.28× | 8.59× | 1.33× |
| agogo · bgl | 11,901–12,000 | 173.7 | 97.4 | 1,066.2 | 90.3 | 1.78× | 10.95× | 0.93× |
| agogo · hdfs | 11,901–12,000 | 154.9 | 82.5 | 908.3 | 87.6 | 1.88× | 11.01× | 1.06× |
| agogo · thunderbird | 11,901–12,000 | 180.3 | 173.8 | 688.4 | 91.9 | 1.04× | 3.96× | 0.53× |

## Cost and regression checks

The first large scan of an eligible set allocated 17,368 extra bytes for Thunderbird, 18,968 for BGL and 19,288 for HDFS on each host. The same harness allocates a fresh input wrapper and measured 16 bytes per later scan for both JARs. These measurements use the scanning thread's allocation counter. Retained heap was not measured. There is no input-sized copy.

For an adversarial example, search a long run of `a` with ten four-unit rules whose first letters never occur. Vary how many rules end in `aa`. This creates false candidates on every probe. The first design stayed on the slow path for one or two candidates per probe. The revised threshold returns to independent searches after the first 256 probes. The 2,048-unit control shows why the table should be lazy. First-scan allocation on Linux went from 18,032 bytes on main to 35,400 in the first trial and 18,040 in the revised one.

At scans 1,161–1,200 on agogo, one to four matching bucket entries cost 86.8–88.6 µs per scan versus 86.1–86.2 µs previously. The residual penalty was 0.8–2.9%. On Apple, the four corresponding medians were within 3% of baseline. A switch from sparse to repetitive text midway through the input improved on both machines. The extra probes before fallback are still a cost on uniformly repetitive inputs.

The control runs several inputs in a fixed sequence in each JVM. A version that avoids JDK search in one scenario can pay for JIT compilation in a later scenario. Use this control to expose failure modes. Its rows are not independent cold starts.

The original 18-case survey preserved all early wins against both engines. RE2/J stayed at 18/18 on both hosts. Early wins over RE# went from 10 to 11 on Apple (HDFS) and 10 to 12 on agogo (BGL and HDFS). Apple BGL was close, with RE# / after at 0.97× in the 12-process repeat. The three logs were all ahead of RE# at scans 81–120. At scans 11,901–12,000 the count was three on Apple and one on agogo.

We archived 1,816 measured processes for the revised candidate. The 18-case survey used three fresh processes per engine and machine. We also ran five sensitive workloads six times per engine, repeated nine uncertain controls with 12 before/after pairs per machine and then tested two of those control concerns with 44 fresh pairs each. No existing lead over either comparator was lost in the four-engine series. The comparisons between the two JARs also matter.

* On Apple, the first twelve pairs on slice-keywords showed a pronounced early difference. The median often straddles a change from about 2.5 ms to 0.6 ms around scans 8–10. In the 44-pair follow-up, the median first run of three consecutive scans below 1 ms began at scan 10 for both builds. Scans 4–12 were 2,403 vs 2,478 µs, but the full jobs were 126.75 vs 126.95 ms. The median paired ratio for scans 4–12 was 0.986× with a 95% bootstrap interval of 0.948–1.019. There is still uncertainty about a small early cost.
* On agogo the first dense Sherlock scan rose from 2.940 to 2.995 ms. This small difference repeated. The 120-scan job including setup was 55.00 vs 55.08 ms. Hold the log change for a combined comparison with the next [Sherlock experiment](2026-12-23-sherlock-triples.md) against the original baseline.

The paired calculation resamples the 44 adjacent before/after ratios 2,000 times. A [separate sensitivity check](data/2026-12-23-log-literals/intervals.csv) resamples the two groups independently 1,000 times, taking the ratio of medians. Its total excludes registration. These are descriptive checks on selected cases, with no multiple-testing adjustment.

## Reproducing the comparison

* The inputs are the original [Loghub 2,000-line datasets](https://github.com/logpai/loghub/tree/dd61d0952749ee7963bde24220d1be5ede023033) as single buffers with the existing ten case-sensitive event rules per dataset. See Jieming Zhu and colleagues, *Loghub: A Large Collection of System Log Datasets for AI-driven Log Analytics*, ISSRE 2023. The search protocol checks a sorted multiset of rule IDs and half-open UTF-16 spans on replay and checks counts on every timed scan.
* The benchmark uses the same driver and inputs for both JARs and rotates engine order across fresh processes. It runs a single worker, Temurin 21.0.13.1 with G1, 512 MiB initial heap and 4 GiB maximum, RE2/J 1.8 and RE# 1.0.6 on .NET 10.0.11. Timing excludes file decoding and process launch. The RE# log adapter uses one expression per rule. No rule has overlapping matches with itself on these three inputs.
* Both hosts passed the offline Java 27 module verification with 398 tests reported and three skipped. The resulting JARs were byte-identical. A deterministic differential test against exact literal enumeration checked 737,977 callbacks over 282 sets and 65 abort and recovery scenarios per host and per JAR. The Java tests cover collisions, block boundaries, duplicate actions, overlap, dispatch limits, long tails, sparse-to-dense transitions and reuse after abort.
* In the [phase data](data/2026-12-23-log-literals/measurements.csv), `first` includes deferred compilation. `early` means scans 4–12, `steady` means scans 81–120 and `last100` means the final 100 scans of the long runs. `job` includes registration and every scan. We sum each process’s times before taking the median across processes. An empty comparator cell means the repeat only compared the two Java JARs.
* The [pilot data](data/2026-12-23-log-literals/pilots.csv) labels the variable-shift version `wu`, the every-pair control `plain`, fixed pairs `pitch`, triples `trip`, the separate per-probe method `flatcall` and the selected table geometry `block`. Pilot `sustained_ms` always refers to the final 40 scans of that series. The 1,024- and 2,048-slot controls were `tight` and `smaller`. The first three screening groups inform the design only. The final comparisons use independently built JARs.

[Input hashes](data/2026-12-23-log-literals/inputs.csv) · [Binary hashes](data/2026-12-23-log-literals/binaries.sha256) · [Allocation probes](data/2026-12-23-log-literals/allocations.csv) · [Repetitive-text measurements](data/2026-12-23-log-literals/repetitions.csv) · [Repetitive-text driver](data/2026-12-23-log-literals/LogControl.java)

[Exact overlap oracle](data/2026-12-23-log-literals/LogOracle.java) · [Thread allocation driver](data/2026-12-23-log-literals/MemoryLane.java)
