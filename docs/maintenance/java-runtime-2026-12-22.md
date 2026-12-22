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

Full local Java 27 verification passes with Maven 3.10.3. Java source files are
unchanged, and all 79 implementation classes are byte-identical to published
2.0.0 when built with the same compiler. The canonical library JAR is also
identical to the security candidate's canonical JAR. The updated configured
project/plugin/Maven inventory has no OSV advisory matches; the unused implicit
Site Plugin findings remain recorded separately.

Paired native measurements on Apple M2 Max and Linux agogo compare patched
Temurin 21.0.13.1+2, 25.0.5.1+2, and 27.0.1.1+4, using the same library classes,
inputs, heap, collector, and correctness expectations. Results and runtime
recommendations are attached before integration. They are workload-specific and
do not establish a universal fastest JDK or a cross-hardware ranking.

Evidence:

- [Resolved Java maintenance dependency audit](2026-12-22-java/osv-report.json)
- [Implementation-class comparison](2026-12-22-java/class-comparison.json)
- [Formatter JDK 27 compatibility release](https://github.com/google/google-java-format/releases/tag/v1.35.0)
- [Current runtime support roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html)
