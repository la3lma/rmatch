# Performance Regression Testing

When contributing to rmatch development, performance regression testing is part
of the work. Almost all plausible matcher improvements are not improvements
until they have been measured against the same inputs, on the same machine, with
the same correctness expectations.

This is especially true for this codebase because many changes that look
locally faster can move work elsewhere: from scanning to compilation, from one
pattern shape to another, from small corpora to large corpora, or from correct
matching to subtly different matching.

## Developer A/B Performance Protocol

Use this workflow for branch-vs-`main` performance checks without keeping the
full benchmark orchestration inside this repository.

1. In `rmatch` on the baseline revision (for example `main`), run correctness
   checks and package the library JAR:

   ```bash
   ./mvnw -q test
   ./mvnw -q -pl rmatch -am -DskipTests package
   ```

2. In a separate checkout of
   [`rmatch-benchmarks`](https://github.com/la3lma/rmatch-benchmarks), verify
   the offline harness, fetch the shared fixtures once, and run the baseline
   JAR:

   ```bash
   python3 -B tools/occasional/check.py
   python3 -B tools/occasional/resharp/fixtures.py --work work/resharp --fetch
   python3 -B tools/occasional/run.py --jar /path/to/baseline-rmatch.jar \
     --data work/resharp/workdata --forks 4 --out results/baseline
   ```

3. Switch `rmatch` to the candidate branch, run the same correctness checks,
   and package the candidate JAR:

   ```bash
   ./mvnw -q test
   ./mvnw -q -pl rmatch -am -DskipTests package
   ```

4. In `rmatch-benchmarks`, rerun the exact same workload configuration against
   the candidate JAR into a fresh output directory:

   ```bash
   python3 -B tools/occasional/run.py --jar /path/to/candidate-rmatch.jar \
     --data work/resharp/workdata --forks 4 --out results/candidate
   ```

5. Compare baseline vs. candidate medians (separating registration, first scan,
   and warm scans 4–12) from the generated artifacts. For paired cross-engine or
   JNI schedules and the 221-rule Gitleaks record benchmark, follow the
   schedules in [`rmatch-benchmarks`](https://github.com/la3lma/rmatch-benchmarks).

Treat the comparison as valid only when:

- The pattern files are byte-identical.
- The corpus files are byte-identical.
- The compared engines report identical match counts and, on replay checks,
  identical rule IDs and half-open `[start, end)` spans.
- The same timing phase is compared on both sides (for example, median of scans
  4–12 vs. registration + 12 scans).
- The run records enough provenance (commit SHA, JAR SHA-256, JDK build, host,
  and worker count) to reproduce the result later.

## Separation of Concerns

The benchmark campaign machinery lives outside the Maven library artifact.
This repository contributes the artifact under test; the benchmark framework
does the multi-engine orchestration, input generation, result capture, and
comparison.

That separation keeps the public Maven artifact small while still making
performance work reproducible enough to trust.
