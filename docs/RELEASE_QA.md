# Android release QA — v1.9.7

This checklist distinguishes build verification, emulator checks and physical-device
acceptance. A green compile/unit-test result is **not** a green end-to-end result.

## Repository and build contract

- Android only: `app` (application), `shared` (domain/search), and `buildSrc`.
- JDK 21, Gradle wrapper 9.5.0, compile/target SDK 37, min SDK 26.
- v1.9.6 used versionCode 125. The candidate is v1.9.7/versionCode 126.
- Application ID remains `eu.kanade.tachiyomi.dnp`. Preserve the existing signing
  key, backup formats, database migrations and extension runtime ABI.
- No historical release, tag, or external repository is removed by Android-only
  cleanup.

## Continuous checks

The Android workflow tests PRs and pushes to main/develop/beta/release branches.
The ordinary build uses a dummy Firebase config and has read-only permissions.
It runs `shared` and Android unit tests, compiles debug and unsigned release APKs,
and runs a comparative variant lint gate.

The lint gate runs the previous v1.9.6 source at the pinned commit
`dbcd6c646bef010ee67e4c5d049744ddef782fa7` in a temporary checkout, with only
its stale daemon JDK criterion aligned to 21. It compares Android lint XML error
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
```

CI attaches compile-check APKs labeled **unsigned-release-check-not-for-install**,
debug APKs, and test/lint reports. It installs the old and new debug APKs into
one clean offline API 35 x86_64 emulator, verifies versionCode and startup, and
checks that an internal test sentinel survives an in-place upgrade. This is a
smoke check, not a test of every user's downloaded chapters or library.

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

The signing job downloads the published v1.9.6 x86_64 APK using its pinned
official release asset SHA-256
`075c70e3c90c98ce0605588624f4f73573e52256c7e550cdba372b11164904a5`.
It verifies actual signatures, compares the candidate signer with the previous
production signer, validates all five APKs' package identity, version and
native ABI sets, and creates SHA256SUMS. A separate offline emulator job
installs the verified production baseline and upgrades to the signed candidate
without uninstalling or clearing app data. This tests real signing compatibility
and launch; physical-device content/backup checks remain required.

The maintainer must review the candidate and complete the device matrix below
before approving a release. After a reviewed merge and creation of a matching
version tag by the maintainer, dispatch the workflow on that existing tag with
`create_release=true` (or explicitly run `./release.sh --approved-release v1.9.7`).
Configure required reviewers for the GitHub `android-release` environment.
Only the final publishing job has repository write permission, waits for signed
upgrade smoke, verifies artifact hashes, and refuses to overwrite an existing
release. Pushing main/branches/tags, or dispatching default inputs, does not
publish a release.

## Physical-device manual acceptance (not exercised by emulator smoke)

Use test accounts and a disposable fixture library, not live production user
data. Back up before upgrade and record fixture counts. Do not auto-clear data
to fix a test.

| Area | Required acceptance |
| --- | --- |
| Existing data | Upgrade signed v1.9.6 to v1.9.7 on a physical ARM64 device, compare library, categories, chapter progress, bookmarks, local history, settings and downloads; uninstall/reinstall is not a substitute. |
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

- Public v1.9.6 x86_64 APK downloaded and SHA-256 verified against the official
  GitHub asset metadata.
- The comparison script has offline fixture tests for line shifts, duplicate
  findings, new fatal errors, non-blocking warnings and missing reports.
- The workflow can be reviewed statically and shell scripts syntax checked;
  these checks do not verify execution on GitHub-hosted Android infrastructure.
- No signed build, emulator, or device result is claimed without the matching
  actual CI/device evidence. Actual candidate results belong in the QA report
  attached to the release review.
