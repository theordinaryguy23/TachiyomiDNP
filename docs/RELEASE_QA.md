# Android release QA — v1.9.8

This checklist distinguishes build verification, emulator checks and physical-device
acceptance. A green compile/unit-test result is **not** a green end-to-end result.

## Repository and build contract

- Android only: `app` (application), `shared` (domain/search), and `buildSrc`.
- JDK 21, Gradle wrapper 9.5.0, compile/target SDK 37, min SDK 26.
- v1.9.7 used versionCode 126. The candidate is v1.9.8/versionCode 127.
- Application ID remains `eu.kanade.tachiyomi.dnp`. Preserve the existing signing
  key, backup formats, database migrations and extension runtime ABI.
- No historical release, tag, or external repository is removed by Android-only
  cleanup.

## Continuous checks

The Android workflow tests PRs and pushes to main/develop/beta/release branches.
The ordinary build uses a dummy Firebase config and has read-only permissions.
It runs `shared` and Android unit tests, compiles debug and unsigned release APKs,
and runs a comparative variant lint gate.

The lint gate runs the previous v1.9.7 source at the pinned commit
`9972b5eee853f0e66741400de62772f7637362e8` in a temporary checkout using JDK 21. It compares Android lint XML error
and fatal counts by issue ID, severity, message and file (not shifted line
numbers). A missing report or new error/fatal fails the gate. Existing debt is
not represented as a clean lint result; warnings are retained in reports for
manual review. It does not replace variant-specific or security audits.

Locally (with an installed Android SDK):

```sh
./gradlew :shared:test :app:testStandardDebugUnitTest
./gradlew :app:lintStandardDebug :app:assembleStandardDebug :app:assembleStandardRelease
python3 scripts/test-check-new-lint.py
python3 scripts/test-parse-apk-signer.py
python3 scripts/test-upgrade-library-fixture.py
```

CI attaches compile-check APKs labeled **unsigned-release-check-not-for-install**,
debug APKs, and test/lint reports. It installs the old and new debug APKs into
one clean offline API 35 x86_64 emulator, verifies versionCode and startup, and
checks an internal sentinel and a disposable 5,000-title library fixture with
5,000 category memberships, 20 chapters, progress, bookmarks and history survive
an in-place upgrade. It checks integrity and foreign keys. The fixture must
survive launching both versions, not just direct SQLite operations. It does
not measure real-device frame times or exhaustively exercise every content source.

## Feature regression and performance evidence

- Reader: queue deduplication, adaptive bounds, rapid-switch latest-wins and
  image budget tests. Auxiliary decode is bounded; original page display is not
  intentionally downsampled by these optimizations.
- Library: parity against a 5,003-title fixture across search queries, cancellation
  and ordering. Host JVM benchmark is not a real device FPS measurement.
- Source Health: session ledger, stale/cancel handling, privacy and classified
  source failures using controlled test fixtures, never third-party live attacks.
- Download: failure and progress states, bounded observation, cancellation and
  existing archive integrity tests.
- UI: settings search state tests and actual offline emulator navigation smoke
  (prompt, no result, clear, matched preference navigation). Failed smoke is
  a release blocker.

Record exact CI run and outcome before publication. Physical device frame time,
all OEM installer paths and live extensions remain outside automated coverage.

## Signed candidate and release path

A push to `release/**` or a version tag automatically requests a **signed
candidate**, but never publishes it. A maintainer can also dispatch
`sign_candidate=true` on a release branch, main or version tag. The signed
candidate waits for tests and debug-upgrade smoke.

The existing repository signing/Firebase secrets must be configured
(`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`,
`GOOGLE_SERVICES_JSON`); missing secrets fail the signed gate instead of
uploading unsigned APKs as a production candidate. Credentials are not logged
or passed to untrusted PR builds.

The signing job downloads the published v1.9.7 x86_64 APK using its pinned
official release asset SHA-256
`d54d7f35cd17246f4818cdf82c7a88442a840fdfef6eb4b99011cedc1e401915`.
It verifies actual signatures, compares the candidate signer with the previous
production signer, validates all five APKs' package identity, version and
native ABI sets, and creates SHA256SUMS. A separate offline emulator job
installs the verified production baseline and upgrades to the signed candidate
without uninstalling or clearing app data. This tests real signing compatibility
and launch. The debug fixture tests database persistence; the production APK is independently signed and exercised in place.

Publication requires the maintainer's authorization and successful candidate review.
The maintainer has authorized strict automated QA in place of mandatory manual
verification. The physical device matrix below remains valuable supplementary
coverage, especially for hardware-dependent features, and untested areas must
be disclosed. After a reviewed merge and creation of a matching
version tag by the maintainer, dispatch the workflow on that existing tag with
`create_release=true` (or explicitly run `./release.sh --approved-release v1.9.8`).
Configure required reviewers for the GitHub `android-release` environment.
Only the final publishing job has repository write permission, waits for signed
upgrade smoke, verifies artifact hashes, and refuses to overwrite an existing
release. The published notes are extracted from the matching version section of
the approved tag's CHANGELOG.md. Pushing main/branches/tags, or dispatching default inputs, does not
publish a release.

## Supplementary physical-device coverage (not a mandatory user action)

Use test accounts and a disposable fixture library, not live production user
data. Back up before upgrade and record fixture counts. Do not auto-clear data
to fix a test.

| Area | Recommended additional acceptance |
| --- | --- |
| Existing data | Upgrade signed v1.9.7 to v1.9.8 on a physical ARM64 device, compare library, categories, chapter progress, bookmarks, local history, settings and downloads; uninstall/reinstall is not a substitute. |
| Android | Check minimum API 26 if available, current supported API 33/35/37 as available, and a HyperOS device for private/default extension installer flows. |
| Cloudflare/errors | Controlled mock/authorized sources only: normal request, official verification required, generic 403/451, 429 backoff, cancellation and offline; no global UA/cookie changes from other hosts, no notification storm. User-completed verification remains manual. |
| Backup | Full and partial local exports; old snapshot survives write failure; full cloud snapshot remains whole; existing backup compatibility; restore corrupt file/permission failure, overlapping request, cancellation and token refresh using test data. |
| Extension | Mixed install/update batch, cancel, timeout, denied permissions, process restart, private update rollback; old extension remains functional after failed replacement. |
| Download/reader | SD/SAF, insufficient space, corrupt image/CBZ, pause/resume, failed rename, reader mode/rotation, background/kill/restart and history identity. Never claim successful download/restore until complete. |
| Security | WebView sensitive headers remain on their authorized origin; test non-exported FileProvider grants, removable storage compatibility and least privilege; do not disclose auth details in logs. |
| Performance | Representative test library, several chapters and large Webtoon images; profile UI and memory before claiming performance gains. |

Record device model, OS/API, APK SHA-256, exact test result, reproduction steps
and any unverified items. Review lint warnings and release notes; verify that no
unintended data migration or broad access change is silently introduced.

## Local evidence for repository/CI cleanup

- Public v1.9.7 x86_64 APK SHA-256 is pinned to official GitHub asset metadata; CI downloads and checks it.
- The comparison script has offline fixture tests for line shifts, duplicate
  findings, new fatal errors, non-blocking warnings and missing reports.
- The workflow can be reviewed statically and shell scripts syntax checked;
  these checks do not verify execution on GitHub-hosted Android infrastructure.
- No signed build, emulator, or device result is claimed without the matching
  actual CI/device evidence. Actual candidate results belong in the QA report
  attached to the release review.
