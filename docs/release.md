# rmatch release process

This document describes the cautious release lane for rmatch.
The detailed living checklist is in
[maven-central-release-checklist.md](maven-central-release-checklist.md).

## Version line

- `1.9.x`: Maven Central release-candidate line. Functionality is useful and
  benchmark-positive, but syntax/API documentation is still being hardened.
- `1.99.x`: optional final pre-2.0 preview line if the syntax/API contract needs
  one last public shakeout.
- `2.0.0` is the first stable release.
- [`3.0.0-RC1`](release-notes-3.0.0-RC1.md) is the first candidate for the
  search and memory improvements and the corrected character class behavior.
- [`3.0.0-RC2`](release-notes-3.0.0-RC2.md) adds ASCII record queries,
  extends bracket syntax and fixes missed matches.

The stable release is `2.0.0`, promoted from `2.0.0-RC1` without library
source or API changes. It requires Java 21 or newer; artifacts compiled with
`--release 21` cannot run on an older JVM. The release notes are
[release-notes-2.0.0.md](release-notes-2.0.0.md), and
the [2.0.0 language contract](https://github.com/la3lma/rmatch/blob/rmatch-2.0.0/docs/regex-syntax-and-semantics.md)
is available at the stable tag.

## Public artifact lane

The public release includes only these two coordinates.

- `no.rmz:rmatch-parent`
- `no.rmz:rmatch`

Keep `rmatch-tester`, `rmatch-vector` and the JNI add-ons outside the
Central release. They require separate builds or serve as local tooling.

## Compatibility policy

Release candidates expose a proposed contract for feedback and may still
change before the final release. Starting with `2.0.0`, semantic
versioning covers the exported `no.rmz.rmatch` API and documented syntax and
matching behavior. Incompatible API removal requires the next major release.
The normal path is deprecation in at least one 2.x minor release followed by
removal in the next major release; severe security or correctness failures may
require a faster, explicitly documented exception.

Run `make api-compat-check` before an RC or final release. The checked-in
`docs/api/2.0.0-public-api.txt` signature covers the six stable types,
unchanged in both 3.0 candidates. Check the additional `AsciiRuleSet` and
`AsciiRuleSet.RuleHit` types with the [record example](api/README.md#find-rule-ids-without-retaining-spans)
against the candidate JAR.

## Signing identity

Release artifacts are signed with:

```text
9017955845408C9B4422B5DE55D9C01E75B1E582
Bjorn Remseth <rmz@rmz.no>
```

The public key is available from `keys.openpgp.org`.

## Local preflight

Run these from a clean release branch:

```bash
mvn -pl rmatch -am clean verify

mvn -pl rmatch -am \
  -Pcentral-release \
  -DskipTests \
  -Dspotbugs.skip=true \
  -Dgpg.keyname=55D9C01E75B1E582 \
  verify
```

Verify signatures:

```bash
for asc in target/*.asc rmatch/target/*.asc; do
  artifact=${asc%.asc}
  gpg --verify "$asc" "$artifact"
done
```

Check that `rmatch` does not leak test dependencies:

```bash
mvn -q -pl rmatch dependency:tree -Dscope=compile
```

Expected compile/runtime dependencies for `no.rmz:rmatch` are empty.

## Maven Central upload

Only after local preflight succeeds and the release notes have been reviewed:

```bash
mvn -pl rmatch -am \
  -Pcentral-release \
  -DskipTests \
  -Dspotbugs.skip=true \
  -Dgpg.keyname=55D9C01E75B1E582 \
  deploy
```

The Central publishing plugin is configured with `autoPublish=false`, so the
upload should land in the Central Portal for manual inspection before final
publication.

Do not push a tag until the Central Portal validation result is known.
