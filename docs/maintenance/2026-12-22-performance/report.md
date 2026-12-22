# rmatch security and Java measurements — 22 December 2026

The maintenance changes retain Java 21 bytecode and the stable 2.0.0 API. All 79 implementation class files are byte-for-byte identical across the released artifact, benchmarked security candidate, and final security/Java candidates. The published library has zero third-party runtime dependencies.

## Paired throughput comparison

Ratios compare each fork with its matching baseline; greater than 1.00 is faster. The aggregate is the geometric mean of the eight scenario/mode median ratios. The range is the observed aggregate range across five forks, not a confidence interval.

| Host | Comparison | Aggregate ratio | Observed fork aggregate range |
|---|---|---:|---:|
| Apple M2 Max | Security candidate / 2.0.0, Java 21 | 0.999 | 0.979–1.043 |
| Apple M2 Max | Java 25 / Java 21, security candidate | 0.975 | 0.947–0.985 |
| Apple M2 Max | Java 27 / Java 21, security candidate | 0.950 | 0.906–0.955 |
| Linux agogo | Security candidate / 2.0.0, Java 21 | 0.995 | 0.965–1.046 |
| Linux agogo | Java 25 / Java 21, security candidate | 1.015 | 0.972–1.033 |
| Linux agogo | Java 27 / Java 21, security candidate | 1.130 | 1.067–1.142 |

The dependency changes alter build tooling and metadata while retaining identical runtime implementation classes. Small timing differences between those artifacts measure run-to-run variation; they do not establish a runtime cost or speedup from the security pins.

## Workload results

Each ratio below is the median of five paired fork ratios. Single means the single-thread matcher; 4 means the explicit four-worker matcher.

| Host | Fixture | Mode | Security / release | Java 25 / 21 | Java 27 / 21 |
|---|---|---|---:|---:|---:|
| Apple M2 Max | diverse-literals-1000-8m | single | 0.976 | 0.960 | 0.772 |
| Apple M2 Max | diverse-literals-1000-8m | 4 | 1.003 | 0.971 | 0.815 |
| Apple M2 Max | diverse-literals-10000-50m | single | 1.004 | 1.001 | 1.134 |
| Apple M2 Max | diverse-literals-10000-50m | 4 | 1.020 | 1.078 | 0.959 |
| Apple M2 Max | mixed-regex-1000-8m | single | 1.033 | 0.921 | 1.015 |
| Apple M2 Max | mixed-regex-1000-8m | 4 | 0.992 | 0.876 | 1.039 |
| Apple M2 Max | mixed-regex-10000-50m | single | 0.972 | 1.005 | 1.049 |
| Apple M2 Max | mixed-regex-10000-50m | 4 | 0.993 | 1.002 | 0.874 |
| Linux agogo | diverse-literals-1000-8m | single | 0.995 | 1.075 | 1.071 |
| Linux agogo | diverse-literals-1000-8m | 4 | 0.973 | 0.986 | 1.567 |
| Linux agogo | diverse-literals-10000-50m | single | 1.003 | 1.020 | 1.037 |
| Linux agogo | diverse-literals-10000-50m | 4 | 1.000 | 1.003 | 1.386 |
| Linux agogo | mixed-regex-1000-8m | single | 0.987 | 1.088 | 1.065 |
| Linux agogo | mixed-regex-1000-8m | 4 | 1.003 | 0.995 | 1.092 |
| Linux agogo | mixed-regex-10000-50m | single | 1.004 | 0.956 | 0.877 |
| Linux agogo | mixed-regex-10000-50m | 4 | 0.994 | 1.002 | 1.080 |

## Method and limits

- 160 independent JVM cases per host: four fixtures, two matcher modes, four artifact/runtime configurations, five forks. Each case has five warmups followed by nine measured scans; configuration order rotates and reverses between forks.
- Synthetic diverse-literal and mixed-regex fixtures contain 1,000 patterns over 8 MiB or 10,000 patterns over 50 MiB. Expected matches are respectively 4,000 / 20,000 / 2,000 / 10,000. Every warmup and measured scan must retain its case count; all 320 admitted cases passed.
- Native ordinary-account execution on both hosts. Apple: M2 Max arm64, 12 logical CPUs, 96 GiB. Agogo: Ryzen 9 9950X3D amd64, 32 logical CPUs, about 124 GiB; measured child processes use CPU affinity 0–3. Both use `-XX:ActiveProcessorCount=4`, G1, `-Xms512m -Xmx2g`, and en/US locale.
- Verified official Temurin 21.0.13.1+2, 25.0.5.1+2, and 27.0.1.1+4 archives. The user’s global Java installations and defaults were not changed.
- The Apple campaign paused after its first complete fork for maintenance build verification. The interrupted next case was discarded and rerun. No builds or tests overlapped the timing windows on either measurement host. This was a normal desktop/server environment, not a thermally controlled laboratory.
- Registration time, first warmup, all individual scans, heap used after timing, and the sum of heap-pool maxima are retained. Registration excludes later lazy compilation; the first warmup captures that additional work. Heap-pool maxima are diagnostic and are neither RSS nor a true simultaneous peak.
- Interpret ratios within each host. These results do not rank the two machines, prove a universal fastest JDK, or benchmark build/download duration. Small changes and individual outliers require caution.

## Provenance

- Harness source commit: `1008135532247c0250fc49c353c2f3351cc13310`. The existing runner only gains heap diagnostics after timing.
- Release source: `b818f5cc3b3bd027ba89b29f2b8db8b159e14425`; release JAR SHA-256: `2981b95622fc0acea718db71823db3bf4fba983fe99bdf1546308fa60b1c95ba`.
- Benchmarked security source: `a2f9bf83737ed387ef791dda8d591d0d41939ad5`; security JAR SHA-256: `1e02d992ebbbfd4cd50faad2969c4240037ab1cd95c33be3eb59f11c8c1c3160`.
- Final security/Java canonical JAR SHA-256: `eb7a55709e7ca1233540a8cbe48423041ebea8f7f0b9afbf9dcec3133d4d5399`. Its 79 implementation class files match the benchmarked JAR and 2.0.0 exactly. Version/module metadata accounts for differences from the release.
- Plan SHA-256: `c7d9449d8b98e746a2313548a98670cb5b608df21d101a86b8bc689b89ba91ec`. The plan locks artifacts, fixtures, runner source/classes, and the campaign driver. Raw commands, exact JVM versions, OS/CPU metadata, timestamps, loads, and correctness receipts are retained.

## Artifacts

- `summary.json`: paired comparisons and host metadata.
- `measurements.csv`: all per-fork post-warmup scan medians, throughput, registration/first-warmup time, heap diagnostics, and counts.
- `raw-cases.jsonl`: all 320 admitted cases, commands, and samples.
- The maintainer retains the complete portable campaign inputs, runner source/classes, and full environment receipts in a local reproducibility bundle. Public command records use `$CAMPAIGN` and `$JDK_ROOT` placeholders; the timing values, hashes, sample arrays, and counts are unchanged. The recorded harness revision is required for a full independent replay.
