# Dependency security review — 22 December 2026

The published library has no third-party runtime dependencies. The expanded
OSV inventory found 27 advisory-matched component versions in the former project,
configured plugins, formatter provisioning, and Maven distribution. The patched
configured/runtime inventory contains 353 component versions and zero advisory
matches at the recorded query time. Five affected versions remain in Maven's
unused implicit Site Plugin; they remain visible in the complete report.

## Changes

- Update affected build plugins and explicitly select maintained clean/install/deploy
  versions. Remove the unused Maven Release Plugin configuration; publication uses
  the Central publishing plugin plus explicit Git tags and GitHub Releases.
- Pin patched dependencies inside twelve plugin realms. Project dependency
  management does not control plugin dependencies, so the pins stay outside the
  library dependency list. See [exact pins](2026-12-22-security/security-pins.json).
- Replace the Spotless integration with `fmt-maven-plugin` 2.29 while retaining
  google-java-format 1.28.0 and existing import ordering. Spotless provisions its
  formatter in a separate graph that cannot use the plugin's patched Guava pin.
  Even the latest formatter declares affected Guava by default. The new integration
  resolves the formatter alongside explicit Guava 33.8.0-jre and patched Lang/Plexus
  dependencies. Java source files remain unchanged, and format/check goals remain.
- Update the wrapper to Maven 3.10.3, whose bundled Guava and Plexus versions are
  patched. Verify the distribution against Apache's published SHA-512 checksum;
  lock its SHA-256 in the wrapper. Maven 3.10 also scopes repository credentials
  to their origins. Pin the executed Exec Plugin rather than resolving a floating
  version during the performance canary.
- Upgrade and immutably pin maintained GitHub Actions, including the patched CodeQL
  action. This repository uses `upload-sarif`, not the advisory's affected `init`
  inputs. No credential exposure is inferred from the inventory.
- Disable checkout credential persistence, restrict greeting jobs to newly opened
  items, and remove the public SARIF job's unnecessary `actions: read` permission.
  Required code-scanning write permission remains unchanged.
- Retain resolved project/plugin inventories in CI and reject builds that silently
  change committed Java formatting.

## Scope and limitations

The resolver also reports Maven's implicit optional Site Plugin. The supported
build/release workflow does not configure or invoke it. Five advisory-matched
versions remain there: Beanutils, three Jetty artifacts, and jsoup. The full
inventory retains their coordinates and advisory IDs. This review does not claim
that every optional plugin Maven could download is safe.

The initial inventory covered Maven-declared project/plugin dependencies. The
expanded audit adds the separately provisioned formatter and Maven's own libraries,
and activates both coverage and Central profiles during collection. The baseline
includes the formatter's affected Guava identified from its published parent POM.
OSV is an advisory inventory, not a proof that code is free of vulnerabilities.
No runtime dependency or new access grant was introduced.

## Validation

Full clean verification passed locally on Java 26 with Maven 3.10.3 and the new
formatter integration. All 79 implementation class files remain byte-for-byte
identical to the published 2.0.0 artifact, including the benchmarked security
candidate. Java source and the stable public API are unchanged. Coverage,
strict unsigned Central-profile packaging, Java 21/25 CI, and the Apple/agogo
measurements passed. All 320 measured JVM cases returned the expected counts;
security-candidate aggregate throughput ratios are 0.999 on Apple and 0.995 on
agogo, within observed fork variation. The implementation classes are identical.
See [the complete measurements](2026-12-22-performance/report.md).

The existing Codacy security workflow had been automatically disabled by GitHub
for inactivity. It was re-enabled with its existing permissions; no new grant
was created. The final pull-request run verifies the updated action lane.

## Repeating the audit

Install the hash-locked optional Python audit tools in a local virtual
environment, then collect from a clean checkout with the wrapper:

```bash
python3 -m venv .venv/audit
.venv/audit/bin/python -m pip install --require-hashes --only-binary=:all: \
  -r scripts/requirements-audit.txt
./mvnw -B -N -Pcentral-release,coverage -Dgpg.skip=true \
  dependency:resolve-plugins -DoutputFile=target/plugin-dependencies.txt
./mvnw -B -pl rmatch dependency:tree -DoutputType=json \
  -DoutputFile=target/project-dependencies.json
.venv/audit/bin/python scripts/audit-resolved-dependencies.py \
  --plugins target/plugin-dependencies.txt \
  --project-tree rmatch/target/project-dependencies.json \
  --pom pom.xml --pom rmatch/pom.xml --pom rmatch-tester/pom.xml \
  --maven-home /path/reported/by/mvnw-version \
  --maven-extra-metadata docs/maintenance/2026-12-22-security/maven-extra-metadata.json \
  --output target/dependency-audit.json
```

The script refuses missing configured plugins, incomplete Maven distributions,
unidentified jars, checksum mismatches, and paginated OSV results. The extra
Maven metadata identifies jars without embedded coordinates by exact hashes,
independently checked against the corresponding Maven Central artifacts.
The helper rejects DTD/entity-bearing XML through `defusedxml` and sends its OSV
query to a fixed HTTPS host and path. Its hash-locked Python dependencies were
separately checked against OSV’s PyPI database with no advisory matches.

## Evidence

- [Expanded baseline](2026-12-22-security/baseline-expanded-osv-report.json)
- [Patched summary](2026-12-22-security/configured-security-summary.json)
- [Patched complete inventory](2026-12-22-security/osv-report.json)
- [Plugin dependency pins](2026-12-22-security/security-pins.json)
- [Maven distribution verification](2026-12-22-security/maven-distribution.json)
- [Official action releases and immutable commits](2026-12-22-security/action-pins.json)
- [Implementation-class comparison](2026-12-22-security/class-comparison.json)
- [Maven 3.10.3 release notes](https://maven.apache.org/docs/3.10.3/release-notes.html)
- [Formatter dependency overrides](https://github.com/spotify/fmt-maven-plugin)
- [CodeQL action advisory](https://github.com/github/codeql-action/security/advisories/GHSA-r4rr-x8p7-qv2x)
