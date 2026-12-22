# Dependency security review — 22 December 2026

The published library has no third-party runtime dependencies. The project/test
and configured Maven-plugin inventory was checked against the OSV Maven database,
including plugin transitive dependencies and the `central-release` profile.
A follow-up check found that Spotless separately provisions its formatter graph;
that graph was outside Maven’s plugin resolver inventory. The former formatter
uses advisory-matched Guava 32.1.3-jre, and even the latest formatter’s default
Guava remains affected. The formatter integration now uses `fmt-maven-plugin`
with the same google-java-format 1.28.0 and explicit patched Guava 33.8.0-jre,
so the complete formatter graph is resolved and audited with the other plugins.
The baseline has 25 configured component versions with advisory matches;
the patched configured graph has zero matches at the recorded query time.

## Changes

- Update affected build plugins and explicitly select maintained clean/install/deploy
  versions. Keep the release lane manually published.
- Pin patched dependencies inside eleven plugin realms. Plugin dependencies do not
  follow project `dependencyManagement`, so the pins deliberately stay outside the
  library's dependency list. Exact coordinates and versions are in
  [security-pins.json](2026-12-22-security/security-pins.json).
- Remove the unused Maven Release Plugin configuration. The documented release
  process uses the Central publishing plugin plus explicit Git tags and GitHub
  Releases; it does not need the old SCM-provider graph.
- Upgrade and immutably pin maintained GitHub Actions, including the patched CodeQL
  action. The repository uses only `upload-sarif`, not the advisory's affected
  `init` inputs. No credential exposure is inferred from this inventory.
- Disable checkout credential persistence, restrict greeting jobs to newly opened
  items, and remove the SARIF job's unnecessary `actions: read` permission for this
  public repository. Required code-scanning write permission remains unchanged.

## Scope and limitations

The complete resolver inventory also includes Maven's implicit optional
Site/Antrun/Release defaults. They are not configured or invoked by this project's
supported build/release workflow. Their advisory matches remain visible in the
[full inventory](2026-12-22-security/osv-report.json); this review does not claim
that every optional plugin a user could ask Maven to download is safe. Use the
supported commands in `CONTRIBUTING.md` and `docs/release.md`.

OSV is an advisory inventory, not a proof that code is free of vulnerabilities.
The source database, query timestamp, exact versions, origins, and advisory IDs
are retained in the receipts. No runtime dependency was introduced.

The formatter integration preserves Google style, import ordering, and both
format and check goals. No check is disabled to hide an advisory.

## Validation

Full clean verification and strict unsigned Central-profile packaging passed on
Java 26. The stable public API signature matches 2.0.0. All 79 implementation
class files are byte-for-byte identical to the published 2.0.0 artifact; only
version/module metadata and build configuration differ. Java 21/25 CI and the
Apple/Linux performance measurements are recorded with the pull request and
follow-up performance report before integration.

## Evidence

- [Baseline configured findings](2026-12-22-security/baseline-configured-findings.json)
- [Patched configured summary](2026-12-22-security/configured-security-summary.json)
- [Patched complete inventory](2026-12-22-security/osv-report.json)
- [Plugin dependency pins](2026-12-22-security/security-pins.json)
- [Official action releases and immutable commits](2026-12-22-security/action-pins.json)
- [Implementation-class comparison](2026-12-22-security/class-comparison.json)
- [OSV query API](https://google.github.io/osv.dev/post-v1-querybatch/)
- [CodeQL action advisory](https://github.com/github/codeql-action/security/advisories/GHSA-r4rr-x8p7-qv2x)
