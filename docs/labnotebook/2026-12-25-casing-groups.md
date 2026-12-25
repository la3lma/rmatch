# Skipping groups of starts for complete ASCII case families

25 December 2026 · ordinary matcher at `2709386` compared with the new search

The Sherlock casing workload registers all 32 spellings of `sherl` in the
[rebar Teddy case](https://github.com/BurntSushi/rebar/blob/463d00f31887e84c38467805b9e3122c314b9521/benchmarks/definitions/aho-corasick/teddy.toml).
It produces 102 events in 594,916 UTF-16 units. The existing plan recognizes
complete case families of four, five and six ASCII letters and checks two
possible starts at a time. A prior study found that Java 27 made the
existing loop faster on Linux and slower on Apple. We kept the Java 21
baseline and tested the same library on both runtimes.

## What the filter proves

For a word of length L, consider L − 1 consecutive starts. All their
candidate strings cover the final pair of the first candidate. For example,
the pair at offsets 3 and 4 in a group of four starts must be one of
`rl`, `er`, `he` or `sh` for a case spelling of `sherl` to match.

The plan maps the low five bits of each UTF-16 unit in that pair to a
1,024-entry byte table. An ASCII case change preserves those five bits.
Bit j means the pair could belong to a match starting at offset j.
A repeated pair sets several bits. Empty masks skip the whole group.
The original exact verifier reads each surviving candidate from the
String, rejects aliases, recovers the correct rule and dispatches the
original action. This preserves overlaps and supplementary-character
offsets. Partial groups at the end are checked one start at a time.

The table costs 1 KiB of payload per case plan. A scan creates no table or
copy of the input. We keep the original pair loop below 262,144 units, or
when at least four of 64 sampled pairs admit candidates. The sample spacing
varies to avoid regularly hitting the same two letters in repetitive text.
It affects only the search strategy. Neither cutoff is a universal optimum.

## What we tried

- Isolating the original two-start filter in a helper helped at first, but
  warmed Apple scans became slower. Keeping verification in a separate
  phase of a nested loop also exposed a Java 27 warmup regression.
- Stepping L − 1 starts with a mask on every iteration improved steady
  state, but the first few Linux Java 27 scans were expensive. A helper
  that finds the next nonempty group kept the common loop small.
- Moving the cursor to the shared character pair improved Apple slightly.
  Keeping it at the group start was much faster on Linux Java 21. The
  group-start version improved both platforms.
- Using the new method for all lengths hurt short and repetitive inputs.
  Passing a String into the old loop then delayed compilation on compact
  text in the Linux Java 27 test. Keeping its original String access in
  that method recovered the early lead.

## How we tested

Each trial uses a fresh process and one matcher worker. Input loading and
process startup are outside the timers. A scan counts callbacks and an
untimed replay verifies sorted rule IDs and half-open UTF-16 offsets.
The median of the per-process medians describes each window. Job times
sum registration and scans inside each process before taking the median.
Controls cover short and long compact text, long wide text, repeated pairs,
dense hits, misleading prefixes and families of four through six letters.
A separate oracle checks buffer identity, every start and abort/retry
behavior below, at and above the grouping threshold.

The references are RE2/J 1.8 on the same JDK as the corresponding Java
run and RE# 1.0.6 on .NET 10.0.11 with one independent matcher per rule.
The timed Java builds use Temurin 21.0.13.1 and 27.0.1.1, G1, a 512 MiB
initial heap and a 4 GiB maximum heap. Individual scans include any
runtime compilation and collection pauses. CPU and JDK effects are
specific to these workloads.

## Results on the original Sherlock case

Median time per scan in microseconds, six fresh processes in each cell.
Early covers scans 4–12 and late covers scans 201–300. The last column
includes registration and all 300 scans, in milliseconds.

| CPU | Runtime | Early before → after | Late before → after | Late RE2/J | Late RE# | Job before → after (ms) |
|---|---|---:|---:|---:|---:|---:|
| Apple M2 Max | Java 21 | 431.06 → 369.27 | 395.68 → 235.22 | 10160.99 | 1687.46 | 168.71 → 118.42 |
| Apple M2 Max | Java 27 | 518.83 → 409.23 | 497.09 → 324.16 | 9873.83 | 1687.46 | 206.10 → 155.51 |
| AMD Ryzen 9 9950X3D on Linux | Java 21 | 478.10 → 217.33 | 470.87 → 130.83 | 1875.72 | 468.85 | 178.46 → 75.00 |
| AMD Ryzen 9 9950X3D on Linux | Java 27 | 415.09 → 215.39 | 408.74 → 276.41 | 1942.54 | 468.85 | 167.43 → 111.08 |

The unmodified matcher beat RE# early on both processors. It fell behind
on Linux Java 21 after RE# accelerated. The grouped search led both
references in the early and late windows on both JDKs and processors.
Registration plus twelve scans also improved in all four configurations.
It is still worth testing both JDKs. The relative order of the two Java
versions on Linux reversed after this change.

## Separate collector control

We ran the same case in six additional fresh Java 27 processes per
combination with GC logging. These samples are separate from the table.
On Apple, the new loop took 327.61 µs with G1 and 323.52 µs with ZGC.
On Linux, the new loop took 276.21 µs with G1 and 179.02 µs with ZGC.
No GC event appeared in these runs. The data rule out reduced collection
pauses as the explanation. Generated code and object layout need separate
controls. We changed no JVM defaults or library requirements.
