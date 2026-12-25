# Dispatching verified sparse Unicode hits

25 December 2026 · compared with `51f839b`

The Chinese subtitle workload looks for `夏洛克·福尔摩斯` in 339,698
UTF-16 units. Only 53 positions have the initial character. Thirty prove
to be full matches. A stronger filter can remove at most 23 false
candidates. The time to traverse the input is a different problem.

The sparse search uses bounded calls to `String.indexOf` over the first
32,768 code units. We kept those calls, the forward step of one UTF-16 unit
and the fallback for dense regions. Earlier attempts with smaller windows
or a callback selected on entry improved some scans and slowed down absent
or changing-density inputs. The new experiment looks up the action only
after `startsWith` verifies the entire word.

Registration is frozen before scanning. When a final `RegexpImpl` has one
action, the search can call it directly with the original buffer and a
half-open span. For multiple actions or a different term implementation,
it keeps the ordinary dispatcher and passes the inclusive end. No action
or cursor is retained between scans.

## Allocation and compilation

In three separate diagnostic processes per JDK and CPU the median
allocation on the scanning thread during scans 201–300 fell from 976
to 16 bytes per scan on Java 21, and from 736 to 16 on Java 27.
This is consistent with saving one iterator per verified hit. It describes
this search and counting callback at this stage of warmup. Escape analysis
can change the cost as the process continues.

We also printed scan markers and compilation diagnostics. On Apple the
first inlining message identifying a UTF-16 character-search intrinsic
appeared around scan 21 on Java 21 and 26–28 on Java 27. It appeared
later on Linux. Compilation and logging are asynchronous. Those markers
show why the early and late samples can differ, without identifying an
exact first scan. The callback change barely affected that timeline.
These diagnostic processes are excluded from timings.

## Subtitle timings with the packaged JARs

Medians of eight fresh processes per engine and host. Scans 4–12 and
201–300 are in microseconds. The last column gives milliseconds including
registration and all 300 scans. Times exclude process launch, input loading
and a separate exact event replay. Java runs use one worker, Temurin
21.0.13.1 or 27.0.1.1, G1 and a 512 MiB initial and 4 GiB maximum heap.
RE2/J 1.8 uses the corresponding JDK. Each host shares one set of RE# 1.0.6
runs on .NET 10.0.11 across the two rows.

| CPU | JDK | Early before → after | Late before → after | Late RE2/J | Late RE# | Job before → after (ms) |
|---|---:|---:|---:|---:|---:|---:|
| Apple M2 Max | 21 | 98.88 → 88.31 | 36.23 → 34.55 | 286.25 | 29.21 | 46.81 → 45.02 |
| Apple M2 Max | 27 | 98.19 → 95.44 | 36.12 → 35.10 | 288.90 | 29.21 | 59.21 → 57.83 |
| Ryzen 9 9950X3D on Linux | 21 | 61.82 → 60.72 | 10.80 → 10.41 | 41.67 | 30.60 | 31.29 → 31.26 |
| Ryzen 9 9950X3D on Linux | 27 | 86.72 → 85.56 | 8.58 → 8.31 | 40.99 | 30.60 | 36.09 → 35.69 |

This recovers some time on Apple. RE# still wins the early window on
both machines and the later window on Apple. The Linux late lead holds.
For the full Java 27 job on Linux, RE2/J still leads at 34.04 ms.
The RE2/J medians on Apple changed substantially between measurement
windows, so these ratios should only be used for the given windows.

We tested absent, mixed-script, dense and sudden-density-transition
controls and replayed 14 inputs with one registration in both orders.
A longer trial used the same method bytecode in a prototype JAR, with
four independent processes per engine and 12,000 scans. The median of
the last 100 scans improved on Apple Java 21 from 33.17 to 32.27 µs,
while the whole job was effectively tied at 443.41 vs 443.74 ms.
Linux Java 21 improved from 109.51 to 103.89 ms for that job. The
Java 27 job was 1% slower on Apple and effectively tied on Linux.
The most consistent benefit is less allocation during warmup.
