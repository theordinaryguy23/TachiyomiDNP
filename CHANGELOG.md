# Changelog

## v2.0.1

### Extension compatibility hotfix
- Register the host Protocol Buffers codec under its public extension API type so extensions that request `ProtoBuf` through Injekt can initialize (reported with Manga UP!).
- Isolate catalogue initializer and linkage errors in Source Health, Browse and global search, including incognito mode. Report extension compatibility errors without exposing private exception text, retrying automatically, or crashing the app. Cancellation and fatal VM errors remain distinct.
- Add offline Android instrumentation and unit coverage for the real app registry, first-page Source Health request, broken initialization, repeated linkage failures and recovery with a healthy source. No database, extension trust or repository migration changes.

## v2.0.0

### Paper & Ink — a new reading experience
- Cover-first Library with a contextual reading-resume section based on real unfinished favorites and persisted reading history, and transient smart shelf filters for reading, unread, downloaded and completed content. Existing categories, compact/list modes, and global search are retained.
- Redesigned manga details offer a clearer cover/title hierarchy, resume/start actions, synopsis, and chapter status. Reader controls and chapter navigation have improved touch targets, page indicators, settings access and reduced-motion behavior. The original image decoding, reading modes, progress and bookmarks are preserved.
- Recents evolves into Activity: clearer Updates, History and Download Queue; Browse adds local source filtering and explicit access to Extensions and Source Health. Progress, errors, retries and empty states are more informative.
- Paper Light and Ink Dark themes introduce crisp near-white and graphite surfaces, cobalt accents, deliberate native typography, and content-led hierarchy. Existing selected themes, AMOLED and dynamic color remain available. Settings and adaptive navigation improve clarity without replacing destination identifiers.
- Compact native toolbar headings and a less obtrusive category jumper reclaim vertical space for cover content. EN/ID labels, touch targets, contrast and semantic accessibility improvements. No database schema migration, desktop port, or Koma changes.

### Reliability
- Remove the redundant secondary overflow menu on Browse; the main More menu remains available, and Source Health Center stays directly accessible in the Browse actions header.
- Fix local manga details and chapter loading: the local source uses its native suspend readers rather than unsupported legacy extension methods; cancellation and fetch flags are retained.

### Backend reliability and efficiency
- Bound genre selection for an exactly seven-genre library, eliminating a possible unbounded selection loop. Preserve shelf selection and selected-chip visibility across list rebinds.
- Replace duplicate reader brightness/filter observers and idle sampling with cancellable, event-driven updates; retain the image cache on normal app switching, clear it under genuine memory pressure. Avoid redundant speculative adjacent-chapter fetches and preserve explicit retries, reading modes and image quality.
- Make Activity observer registration idempotent; use an indexed first-match lookup instead of repeated scans when binding download status. Remove unobserved queue events. Reorder downloads with one persisted snapshot and one structural update, retaining partial files and verified downloads. A cancelled WorkManager job pauses only its owned downloader generation.
- Reduce redundant Library work with a narrow recent-title candidate ID projection, single-active resume refreshes, reuse of download badge counts, and bounded invalidation-aware local-language caching. Preserve exact reading-history eligibility and tap revalidation; close local metadata streams.
- Respect disabled automatic app, extension and local backup settings before scheduling or doing network/database work. Coalesce automatic app update checks, while preserving manual updates and OS installer approval. Delayed tracker updates retain failed and concurrently enqueued progress, respect cancellation and remove only acknowledged entries.
- Start with no extension repository on a fresh install. Keep explicitly configured repository choices, support user-added compatible repositories, and point project help to TachiyomiDNP. Retain upstream attribution and license notices.
- Optional, unobtrusive support link in About and README; all app features remain free and ad-free.

### Quality assurance
- Automated gates cover unit/regression tests, comparative lint, Android 35 native screenshot/reading journeys, a 5,000-title data-preserving upgrade fixture, staged OTA system installer confirmation, and production signer/ABI/identity/checksum verification. Physical device performance and OEM-specific behavior are reported separately from emulator evidence.

## v1.9.9

### Important: one-time upgrade on affected Xiaomi, POCO and Redmi devices
The first OTA from an older version uses that version's updater. If the old updater stays on **Installing**, download the [official ARM64 APK](https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.9/TachiyomiDNP-1.9.9-release-arm64-v8a.apk) and install it over your existing app. **Do not uninstall or clear app data.** The revised OTA flow takes effect after v1.9.9 is installed. Other devices can continue using their normal update path.

### Update reliability
- Download and validate OTA APKs as before, then use explicit Android installation approval on Xiaomi, Redmi and POCO devices instead of attempting unattended installation.
- Present system confirmation through a tappable notification; persist and reconcile the active self-update session, offer recovery or cancellation for stalled sessions, and clear stale update notifications after successful replacement.
- Reuse verified pending APKs, including offline installation from About, and keep package/version/signer validation intact.
- Strict automated QA compares against published v1.9.8, including signed in-place upgrade and staged OTA installer UI on Android 35. Physical HyperOS/MagicOS Android 17 and end-to-end OTA download are not verified. No database migration, desktop port, or Koma changes.

## v1.9.8

### Reader and library performance
- Coalesce duplicate page requests, prioritize visible pages and adapt speculative preloading to memory/network conditions. Keep the original display resolution; bound auxiliary preview processing and keep costly Webtoon transforms off the UI thread.
- Serialize chapter loading, ignore stale rapid-switch completions and preserve the visible chapter's reading progress.
- Make library search cancellable and generation-safe with debounced background filtering; coalesce refreshes, index manual category sort order and batch tracker reads. No new database migration is required.

### Source Health Center
- View the last catalogue request status per installed online source, including verification required, blocked, rate-limited, network errors and healthy results.
- Explicitly check one source or open visible WebView where verification is required. The screen does not automatically probe sources, rotate cookies, or solve challenges.
- Copy an aggregate redacted diagnostic summary. Incognito requests are excluded; health observations remain session-local.

### Download experience
- Distinguish queued, paused, preparation, transfer, saving and failed states with actionable localized explanations.
- Retry failed chapters explicitly and display bounded live per-chapter progress without rebuilding the whole queue for each byte update.
- Preserve the v1.9.7 integrity and validated archive-finalization safeguards.

### Interface and QA
- Settings search now clearly shows loading, query prompt, results, empty and retry states. Improved accessible shared empty views and action touch targets.
- English and Indonesian labels for new features.
- Comparative lint, signed APK identity and in-place upgrade pinned to published v1.9.7; new tests for a 5,000-title library, rapid chapter switches, download failure/cancel and source health. The debug emulator also validates a seeded library, chapter progress, history and settings search navigation.
- Android only; Koma and historical releases are unchanged.

## v1.9.7

### Stability, data safety and security
- **Source reliability**: Recognize official challenge responses and distinguish source errors from empty results; keep configured User-Agent and cookies stable. Verification now uses the visible source WebView when needed, followed by an explicit retry. Bound HTTP 429 retries and respect Retry-After; cancel stale search work and allow retries for individual failed sources.
- **Backups**: Keep complete Drive snapshots separate from manual partial exports, validate before publishing or rotating local automatic backups, verify remote size/checksum, refresh expired authorization on supported operations, serialize backup/restore, and preserve history of read manga outside the library. Local and cloud outcomes are reported separately. Retire automatic legacy Firestore writes; offer explicit additive recovery without deleting existing records.
- **Extension and app updates**: Verify package/version/signing identity, bound and reconcile installer operations, reject stale callbacks, and retain the installed private extension if an update cannot be committed. Preserve platform approval; on devices where the normal installer is unavailable, choose a supported installer explicitly. Stage app update APKs in private storage before verified installation.
- **Downloads and reader**: Verify completed pages and CBZ structure before marking chapters downloaded or deleting staging data; retain valid pages on failure. Isolate chapter history by database ID, serialize reader settings writes, and make selected Manga Details operations asynchronous. Record successful library updates only after completion.
- **Security**: Restrict shared-file provider roots, enable Safe Browsing, isolate authenticated HTTPS clients from source cookies, and restrict WebView private headers to the intended origin. No automatic challenge solving or cookie-rotation loop.
- **Scope**: Released 2026-12-29 (WIB) after all five CI jobs passed; the maintainer reported no device issues. Hardware-specific behavior remains subject to the device coverage documented in `docs/RELEASE_QA.md`.

### Android-only repository and release QA
- Retired the experimental non-Android application module and its CI workflow; retained the common Kotlin domain/search module used by Android. Existing releases and history are unchanged.
- Added Android regression gates for new lint errors, APK signatures, emulator installation and upgrade, and explicit maintainer-approved publishing.
- AI-assisted development and review credit: Flop (OpenAI AI assistant).

## v1.9.6

### Bug Fixes & Stability Improvements
- **Extension Batch Updates ("Update all")**: Serialized multi-extension updates in `ExtensionInstallerJob` and guarded OS installations (`PackageInstaller` and private installs) with an `installMutex` so overlapping sessions and confirmation dialogs no longer collide, stall, or drop remaining extensions.
- **Extension Installer Reliability**: Replaced unsynchronized download/session maps with `ConcurrentHashMap`, synchronized `DownloadCompletionReceiver` registration/unregistration, buffered `downloadSharedFlow` with per-package `Channel` subscriptions so fast completions/errors are never missed, moved APK session streaming and private installs off the main thread, registered `setInstalling` before `session.commit` with `appPackageName`/`installReason` metadata, passed `EXTRA_PKG_NAME` through callbacks, and fixed `pollStatus`/`pollInstallStatus` coroutine leaks and premature `Done` emissions (adding a vanished-session fallback).
- **Extension UI State & Accounting**: Stopped counting failed (`InstallStep.Error`) extensions as installed or decrementing update counts, switched `ExtensionInstallerJob` to `ExistingWorkPolicy.APPEND_OR_REPLACE`, preserved sibling `Pending`/`Installing`/`Retry` states across `"Finished/<pkg>"` events in `ExtensionBottomPresenter`, fixed `Update all` header button state calculation, and fixed non-local returns in `ExtensionBottomSheet`.

## v1.9.5

### Bug Fixes & Stability Improvements
- **Cloud Sync (Firestore)**: Added deterministic SHA-256 natural keys (`SyncKeyHelper`) for manga, categories, manga-category links, and reading history to eliminate cross-device SQLite ID collisions; preserved `remote.favorite` on new entries; propagated unfavorited previously-synced entries during full sync; inserted missing history rows and preserved `maxOf(local, remote)` `time_read`; switched sync merge comparisons to dedicated watermark preferences; and reordered `SyncWorker` to merge remote changes before uploading local state.
- **Cloudflare Bypass**: Read existing `cf_clearance` before clearing it, preserved rotated `User-Agent` across retries, converted shared bypass flags to `AtomicBoolean`, checked JS/Turnstile DOM markers before aborting on HTTP 200 challenge pages, and removed HTTP `429` from `ERROR_CODES`.
- **Extension Repos, Reader & Trackers**: Added descriptive errors on empty repos and recursion depth/cycle guards in `ExtensionApi`; stopped double-appending `/index.pb` and tightened Keiyoushi repo matching in `RepoPresenter`; fixed temp `.cbz` cleanup on copy errors in `DownloadPageLoader`; replaced unimplemented `TODO(...)` tracker `search()` calls in `Kavita`, `Komga`, and `Suwayomi` with `emptyList()`; and fixed coroutine leaks with `SupervisorJob()` and `onDestroy` cancellation in presenters and dialogs.
- **Desktop**: Cancelled stale in-flight MangaDex details/chapters requests, converted HTTP calls to cancellable `sendAsync` with HTTP `429` retry/backoff, updated `User-Agent` to `1.9.5`, aligned `kotlinx-coroutines` / `kotlinx-serialization` to `1.11.0`, and added unit tests in `windows-desktop.yml`.
- **Build, Manifest, Auth & Scripts**: Stopped signing `debug` builds with the release keystore; added `maxSdkVersion="29"` on `WRITE_EXTERNAL_STORAGE`, removed deprecated `preserveLegacyExternalStorage`, and exported `UpdatesGridGlanceReceiver` and `SyncBootReceiver`; removed the hardcoded fallback `default_web_client_id` in `GoogleAuthManager` and isolated sign-out calls; fixed `release.sh`, `scripts/setup-firebase.sh`, redundant rename step in `build.yml`, `.gitignore` (`.artifacts/`), and `README.md`.

## v1.9.4

### Bug Fixes & Stability Improvements
- **Cloud Sync (Firestore)**: Fixed invalid collection/document path segment parity in `LibrarySyncManager`, fixed `"m_"`/`"c_"` document ID prefix parsing so synced library entries and categories are no longer dropped, fixed seconds-vs-milliseconds timestamp comparison during library merge, and chunked cloud deletions into 500-document batches.
- **Google Drive Backup**: Fixed manual "Sync Now" failing with `IllegalStateException("Failed to get handle on file")`, added automatic OAuth token refresh retry on HTTP `401` during upload, and removed duplicate sign-in result handlers.
- **Networking & Cloudflare Bypass**: Fixed `AndroidCookieJar.remove()` whitespace trimming so `cf_clearance` cookies are properly cleared on retry, removed duplicate `CloudflareInterceptor` registration, moved WebView outdated toast to the UI thread, capped `peekBody` to 1 MiB, and closed leaked responses on retry exhaustion.
- **Extension Repositories & Updater**: Fixed `RepoPresenter.normalizeRepoUrl()` compatibility with `repoRegex`, improved `ExtensionApi` URL resolution and `libVersion` filtering on protobuf indexes, added support for both `tachiyomidnp://` and `tachiyomi://` `add-repo` deep links, and fixed `x86` vs `x86_64` ABI matching in `GithubRelease`.
- **Reader, Global Search & Memory**: Added streaming `searchFlow` in `GlobalSearchService` with background IO persistence, fixed `MigrationListController` early return and lifecycle leaks, guarded `BitmapFactory.decodeByteArray` against `null` returns, recycled temporary bitmaps, and added SAF `.cbz` archive fallback in `DownloadPageLoader`.

## v1.9.2

### Network & Rate Limiting Fixes
- **Fixed Rate Limiting Bug**: Resolved issue in `RateLimitInterceptor` and `SpecificHostRateLimitInterceptor` where requests bypassed throttling and triggered `HTTP error 429` (Too Many Requests).
- **Automated HTTP 429 Retry**: Added automatic retry backoff (respecting `Retry-After` header or exponential delay) for transient rate limit responses.
- **Enhanced Cloudflare Bypass**: Expanded `CloudflareInterceptor` to handle HTTP 429 Cloudflare Turnstile/Managed Challenges during searches.

### UI & Settings Optimization
- **Cleaned Up Settings**: Streamlined settings categories, hiding internal debug diagnostics in release builds and removing redundant link options.
- **Simplified Backup & Sync Menus**: Consolidated cloud backups into a single fully functional Google Drive sync implementation and removed duplicate non-functional sync menus.
- **Improved Error Messaging**: Display clearer, user-friendly messages when rate limits or HTTP errors occur.

## v1.9.1

### New Features
- **Cloud Sync**: Initial support for Google Drive sync (History, Library, and Categories).
- **Sync Settings**: New dedicated settings menu for cloud synchronization.
- **Improved Extension Repos**: Auto-completion and display now favor the modern `index.pb` format.

### Bug Fixes
- Fixed "Failed to fetch available extensions" caused by incorrect GZIP decompression handling.
- Fixed version compatibility check by increasing supported `LIB_VERSION_MAX` to 1.6.

### Performance & Stability
- Updated various internal dependencies for better stability.
- Improved network response parsing robustness.


## v1.9.0-beta1

### New Features
- Support protobuf extension index format (Keiyoushi v2)
- Backward compatible with legacy JSON extension repos
- Auto-detect repo.json, index.pb, and index.min.json

## v1.8.2

### Performance
- More stable network connections with OkHttp 4.12.0 (downgraded from unstable 5.0.0-alpha.14)

### New Features
- Default extension repo (keiyoushi) pre-configured — no more "Failed to fetch available extensions" on first launch
- APK filenames now include version number (e.g., TachiyomiDNP-1.8.2-Standard-Release.apk)

## v1.8.1

### Bug Fixes
- Fixed "Failed to fetch available extensions" error on first launch

### Performance
- Downgraded OkHttp from 5.0.0-alpha.14 to stable 4.12.0 to fix SocketException crashes

## v1.8.0

- Initial release based on TachiyomiJ2K
- Package: eu.kanade.tachiyomi.dnp