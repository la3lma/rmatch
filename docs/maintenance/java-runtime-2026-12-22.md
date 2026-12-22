# Java runtime assessment — 22 December 2026

Keep the published library's minimum at Java 21. A newer runtime can supply its
JIT and runtime improvements while executing the existing Java 21 bytecode;
raising the minimum does not unlock those benefits. No newer language or API
feature is needed for this maintenance work.

The compatibility matrix now verifies Java 21, Java 25 (current LTS), and Java 27
(current GA). CI checks remote patch metadata instead of accepting an older
matching major from the runner cache. The formatter moves from google-java-format 1.28.0 to 1.36.1 to fix
its JDK 27 compiler-tree incompatibility. This retains the existing formatting
without source churn. Byte Buddy core and its test agent are aligned at 1.18.11.
All test/tool dependencies remain outside the published library's runtime graph.

Full native Java 27 verification passes with Maven 3.10.3 on both Apple and
agogo. Agogo uses an isolated public Maven repository, credential-free task
settings, and four active processors. Linux CI also verifies Java 21/25/27. Java source files are
unchanged, and all 79 implementation classes are byte-identical to published
2.0.0 when built with the same compiler. The canonical library JAR is also
identical to the security candidate's canonical JAR. The updated configured
project/plugin/Maven inventory has no OSV advisory matches; the unused implicit
Site Plugin findings remain recorded separately.

Paired native measurements on Apple M2 Max and Linux agogo compare patched
Temurin 21.0.13.1+2, 25.0.5.1+2, and 27.0.1.1+4, using the same library classes,
inputs, heap, collector, and correctness expectations. All 320 JVM cases returned the expected match counts. The paired throughput
ratios below compare each runtime with Java 21, using the same security artifact.

| Host | Java 25 / 21 | Java 27 / 21 |
|---|---:|---:|
| Apple M2 Max | 0.975 | 0.950 |
| Linux agogo | 1.015 | 1.130 |

Java 27 improves several Linux cases, but the mixed-regex 10k/50 MiB single-thread
case has a 0.877 ratio. On Apple, some literal cases and the large four-worker
mixed case are slower. Java 25 also has an Apple case at 0.876. These results
support retaining Java 21 as the performance baseline and choosing newer runtimes
for the application’s actual workloads. Current patched Java 25 LTS is a supported
choice for routine development; increasing the library minimum is unnecessary.
See [the complete report](2026-12-22-performance/report.md) for scenario results,
fork variation, exact versions, methodology, and limitations.

Evidence:

- [Resolved Java maintenance dependency audit](2026-12-22-java/osv-report.json)
- [Native agogo Java 27 verification](2026-12-22-java/native-agogo-java27-verification.json)
- [Java 21/25/27 CI](https://github.com/la3lma/rmatch/actions/runs/51186372899)
- [Implementation-class comparison](2026-12-22-java/class-comparison.json)
- [Formatter JDK 27 compatibility release](https://github.com/google/google-java-format/releases/tag/v1.35.0)
- [Current runtime support roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html)
