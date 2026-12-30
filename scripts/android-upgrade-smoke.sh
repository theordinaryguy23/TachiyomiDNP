#!/usr/bin/env bash
# CI-only smoke on a clean, temporary Android 35 emulator. The debug variant
# also requires private-data sentinel and real library fixture survival.
set -euo pipefail
baseline="${1:?Usage: android-upgrade-smoke.sh baseline.apk candidate.apk debug|release|visual}"
candidate="${2:?Usage: android-upgrade-smoke.sh baseline.apk candidate.apk debug|release}"
mode="${3:?Specify debug, release, or visual}"
[[ "$mode" == debug || "$mode" == release || "$mode" == visual ]] || { echo 'Invalid smoke mode' >&2; exit 2; }
[[ -s "$baseline" && -s "$candidate" ]] || { echo 'Both APK files are required' >&2; exit 2; }
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Upgrade smoke is CI-only' >&2; exit 2; }
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
candidate_code="$(sed -nE 's/^ *const val versionCode = ([0-9]+)$/\1/p' "$repo/buildSrc/src/main/kotlin/Dependencies.kt")"
package='eu.kanade.tachiyomi.dnp'
component="$package/eu.kanade.tachiyomi.ui.main.MainActivity"
logs="${RUNNER_TEMP:-/tmp}/tachi-emulator-$mode"
mkdir -p "$logs"

sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$sdk" ]] || { echo 'Android SDK is required' >&2; exit 2; }
export PATH="$sdk/emulator:$sdk/platform-tools:$sdk/cmdline-tools/latest/bin:$PATH"
export ANDROID_AVD_HOME="$logs/avd"
mkdir -p "$ANDROID_AVD_HOME"
[[ -r /dev/kvm && -w /dev/kvm ]] || { echo 'KVM unavailable; cannot verify emulator smoke' >&2; exit 2; }
image='system-images;android-35;google_apis;x86_64'
# Do not let ADB fall back to a physical device or an unrelated emulator.
# Fail rather than interfere with an existing occupant of our emulator port.
export ANDROID_SERIAL=emulator-5554
adb start-server
device_list="$(adb devices)"
if awk '$1 == "emulator-5554" { found=1 } END { exit !found }' <<< "$device_list"; then
    echo 'Refusing to use an already connected emulator at port 5554' >&2
    exit 1
fi
sdkmanager --install "$image"
printf 'no\n' | avdmanager create avd --force --name tachi-upgrade -k "$image"
# The CI emulator must not sign in to accounts or query real content sources.
emulator -avd tachi-upgrade -port 5554 -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect >"$logs/emulator.log" 2>&1 &
emu_pid=$!
cleanup() {
    # The serial is pinned above. Verify this run still owns its emulator
    # process before using a console command that powers off the emulator.
    if kill -0 "$emu_pid" 2>/dev/null; then
        adb logcat -d >"$logs/logcat.log" 2>/dev/null || true
        adb emu kill >/dev/null 2>&1 || true
    fi
    kill "$emu_pid" 2>/dev/null || true
}
trap cleanup EXIT
timeout 300 adb wait-for-device
ready=false
for ((attempt=0; attempt<150; attempt++)); do
    if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then
        ready=true
        break
    fi
    sleep 2
done
[[ "$ready" == true ]] || { echo 'Emulator did not finish booting' >&2; exit 1; }
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ||
   "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]] || {
    echo 'Refusing to run offline-install or fixture commands on a non-emulator' >&2
    exit 1
}
adb shell input keyevent 82
adb shell svc wifi disable
adb shell svc data disable

install() {
    local file="$1" output
    output="$(adb install --no-streaming -r "$file")" || { echo "$output" >&2; return 1; }
    printf '%s\n' "$output"
    grep -q 'Success' <<< "$output"
}

verify_version() {
    local version_code="$1" dump
    dump="$(adb shell dumpsys package "$package")"
    grep -Eq "versionCode=$version_code([[:space:]]|$)" <<< "$dump"
}

# On API 35, an unanswered first-run notification prompt can outlive an
# app force-stop: am start may then return GrantPermissionsActivity, not
# our process. This is a controlled fixture permission, not an app change
# or a system installer approval. The visual/data/OTA journey is tested
# after a deterministic ordinary notifications-permitted setup.
notification_permission() {
    local expected="$1" dump
    dump="$(adb shell dumpsys package "$package")"
    grep -Eq "android\\.permission\\.POST_NOTIFICATIONS: granted=$expected([,[:space:]]|$)" <<< "$dump" || {
        echo "Unexpected notifications grant state (want $expected)" >&2
        return 1
    }
}

grant_fixture_notifications() {
    adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
    notification_permission true
    echo 'PASS: disposable emulator notification fixture granted'
}

launch() {
    local phase="$1"
    adb logcat -b crash -c
    adb shell am force-stop "$package"
    adb shell am start -W -n "$component" >"$logs/$phase-start.log"
    cat "$logs/$phase-start.log"
    grep -q 'Status: ok' "$logs/$phase-start.log"
    sleep 10
    adb shell pidof "$package" | grep -Eq '[0-9]+'
    adb logcat -b crash -d >"$logs/$phase-crash.log"
    if grep -Fq "Process: $package," "$logs/$phase-crash.log"; then
        cat "$logs/$phase-crash.log"
        echo "App crashed during $phase" >&2
        return 1
    fi
}

install "$baseline"
grant_fixture_notifications
# The debug/visual comparator remains 1.9.9 for continuity. Signed upgrades
# start from the latest published 2.0.0 (code 129), never an older substitute.
if [[ "$mode" == release ]]; then verify_version 129; else verify_version 128; fi
launch baseline
adb shell am force-stop "$package"
if [[ "$mode" == debug || "$mode" == visual ]]; then
    adb shell "run-as $package sh -c 'mkdir -p files && echo tachi-v199-upgrade-check > files/ci-upgrade-sentinel'"
    if [[ "$mode" == debug ]]; then
        python3 "$repo/scripts/extension-repo-policy-smoke.py" --mode seed --output "$logs/repo-seed" | tee "$logs/repo-seed.log"
    fi
    # Only the disposable debuggable CI app is seeded; release app data remains inaccessible.
    # Preserve a WAL snapshot if present and let SQLite checkpoint it before installing the fixture.
    snapshot_db() {
        local target="$1"
        rm -f "$target-wal" "$target-shm"
        # shell -T uses the shell protocol without PTY conversion and preserves
        # the remote command exit status, unlike legacy exec-out.
        adb shell -T run-as "$package" cat databases/tachiyomi.db >"$target"
        [[ -s "$target" ]]
        if adb shell run-as "$package" test -s databases/tachiyomi.db-wal; then
            adb shell -T run-as "$package" cat databases/tachiyomi.db-wal >"$target-wal"
            [[ -s "$target-wal" ]]
        fi
    }
    snapshot_db "$logs/baseline-fixture.db"
    python3 "$repo/scripts/upgrade-library-fixture.py" seed "$logs/baseline-fixture.db" | tee "$logs/fixture-before.log"
    if [[ "$mode" == visual ]]; then
        [[ "$GITHUB_ACTIONS" == true ]] || { echo "Visual fixture is CI-only" >&2; exit 1; }
        # Only this disposable emulator; ordinary local-source access, no user data.
        adb shell appops set "$package" MANAGE_EXTERNAL_STORAGE allow
        python3 "$repo/scripts/v200-visual-fixture.py" "$logs/baseline-fixture.db" "$logs/local-fixture"
        adb shell mkdir -p /sdcard/Tachiyomi/local
        for dir in "$logs/local-fixture"/*; do
            adb push "$dir" /sdcard/Tachiyomi/local/
        done
    fi
    # Stream into an app-private staging file rather than relying on the
    # run-as SELinux domain's ability to traverse /data/local/tmp.
    adb shell -T "run-as $package sh -c 'umask 077 && cat > databases/ci-fixture.db'" <"$logs/baseline-fixture.db"
    expected_fixture_hash="$(sha256sum "$logs/baseline-fixture.db" | cut -d' ' -f1)"
    actual_fixture_hash="$(adb shell run-as "$package" sha256sum databases/ci-fixture.db | cut -d' ' -f1)"
    [[ "$expected_fixture_hash" == "$actual_fixture_hash" ]]
    # The app is force-stopped and the staging DB is checkpointed. Replace
    # only after verifying the streamed bytes; old WAL files are obsolete.
    adb shell "run-as $package sh -c 'rm -f databases/tachiyomi.db-wal databases/tachiyomi.db-shm && mv -f databases/ci-fixture.db databases/tachiyomi.db'"
    launch baseline-fixture
    adb shell am force-stop "$package"
    snapshot_db "$logs/baseline-readback.db"
    python3 "$repo/scripts/upgrade-library-fixture.py" verify "$logs/baseline-readback.db" | tee "$logs/fixture-baseline.log"
    if [[ "$mode" == visual ]]; then
        python3 "$repo/scripts/v200-native-visual-smoke.py" --phase baseline --output "$logs/native/baseline" | tee "$logs/visual-baseline.log"
        # Restore the *same* synthetic initial visual DB before candidate upgrade.
        # This is separate from debug-upgrade-smoke, which never restores data.
        # No personal device or user data is used in this isolated comparison.
        adb shell am force-stop "$package"
        adb shell -T "run-as $package sh -c 'umask 077 && cat > databases/ci-fixture.db'" <"$logs/baseline-fixture.db"
        restored_hash="$(adb shell run-as "$package" sha256sum databases/ci-fixture.db | cut -d' ' -f1)"
        [[ "$expected_fixture_hash" == "$restored_hash" ]]
        adb shell "run-as $package sh -c 'rm -f databases/tachiyomi.db-wal databases/tachiyomi.db-shm && mv -f databases/ci-fixture.db databases/tachiyomi.db'"
    fi
fi

# No uninstall, clear-data, or downgrade flag: this must be an in-place upgrade.
install "$candidate"
verify_version "$candidate_code"
notification_permission true
launch candidate
if [[ "$mode" == visual ]]; then
    adb shell appops set "$package" MANAGE_EXTERNAL_STORAGE allow
    python3 "$repo/scripts/v200-native-visual-smoke.py" --phase candidate --output "$logs/native/candidate" | tee "$logs/visual-candidate.log"
    adb shell am force-stop "$package"
    snapshot_db "$logs/visual-candidate-readback.db"
    python3 "$repo/scripts/upgrade-library-fixture.py" verify "$logs/visual-candidate-readback.db" | tee "$logs/visual-fixture-after.log"
    python3 "$repo/scripts/v200-visual-report.py" "$logs/native"
fi
if [[ "$mode" == debug ]]; then
    sentinel="$(adb shell run-as "$package" cat files/ci-upgrade-sentinel | tr -d '\r')"
    [[ "$sentinel" == 'tachi-v199-upgrade-check' ]] || { echo 'Private data sentinel missing' >&2; exit 1; }
    adb shell am force-stop "$package"
    snapshot_db "$logs/candidate-readback.db"
    python3 "$repo/scripts/upgrade-library-fixture.py" verify "$logs/candidate-readback.db" | tee "$logs/fixture-after.log"
    python3 "$repo/scripts/extension-repo-policy-smoke.py" --mode verify-explicit --output "$logs/repo-upgrade" | tee "$logs/repo-upgrade.log"
    launch candidate-settings-ui
    python3 "$repo/scripts/settings-search-ui-smoke.py" --output "$logs/settings-search" | tee "$logs/settings-search.log"
    instrumentation="${4:?debug OTA instrumentation APK required}"
    next_apk="${5:?debug next-version OTA APK required}"
    [[ -s "$instrumentation" && -s "$next_apk" ]]
    # Only emulator: grant ordinary app notification/source-install capabilities so the
    # actual explicit Android confirmation UI can be exercised, not bypassed.
    adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
    adb shell appops set "$package" REQUEST_INSTALL_PACKAGES allow
    adb install --no-streaming -r -t "$instrumentation" | tee "$logs/instrumentation-install.log"
    grep -q Success "$logs/instrumentation-install.log"
    adb shell am instrument -w -e class eu.kanade.tachiyomi.data.preference.ExtensionRepoDefaultsTest "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$logs/repo-instrumentation.log"
    grep -F 'OK (1 test)' "$logs/repo-instrumentation.log"
    adb shell am instrument -w -e class eu.kanade.tachiyomi.network.ExtensionCompatibilitySmokeTest "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$logs/extension-compatibility-instrumentation.log"
    grep -F 'OK (3 tests)' "$logs/extension-compatibility-instrumentation.log"
    if grep -Eq 'FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$logs/extension-compatibility-instrumentation.log"; then exit 1; fi
    adb shell am force-stop "$package"
    adb shell -T "run-as $package sh -c 'umask 077; mkdir -p cache/app_updates; cat > cache/app_updates/update-ci-fixture.apk'" <"$next_apk"
    expected_next="$(sha256sum "$next_apk" | cut -d' ' -f1)"
    actual_next="$(adb shell run-as "$package" sha256sum cache/app_updates/update-ci-fixture.apk | cut -d' ' -f1)"
    [[ "$expected_next" == "$actual_next" ]]
    adb shell am instrument -w -e class eu.kanade.tachiyomi.data.updater.OtaInstallSmokeTest "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$logs/ota-instrumentation.log"
    grep -F 'OK (1 test)' "$logs/ota-instrumentation.log"
    # Force-stop/relaunch proves the persisted verified OTA can be recovered.
    launch candidate-ota-recovery
    python3 "$repo/scripts/ota-installer-ui-smoke.py" --package "$package" --version "$((candidate_code + 1))" --output "$logs/ota-ui" | tee "$logs/ota-ui.log"
    verify_version "$((candidate_code + 1))"
    launch ota-installed-next
    adb shell am force-stop "$package"
    snapshot_db "$logs/ota-readback.db"
    python3 "$repo/scripts/upgrade-library-fixture.py" verify "$logs/ota-readback.db" | tee "$logs/fixture-ota.log"
    if adb shell run-as "$package" cat "shared_prefs/${package}_preferences.xml" | grep -q 'ota_self_session'; then
        echo 'Stale persisted OTA session survived replacement' >&2
        exit 1
    fi
    # All in-place upgrade and OTA assertions above have completed. Separate
    # clean-install policy test on this disposable debug emulator only; never
    # reset the upgrade/OTA fixture before its preservation has been verified.
    echo 'Starting isolated fresh-install extension repository policy test'
    adb uninstall "$package" | tee "$logs/repo-fresh-uninstall.log"
    grep -F 'Success' "$logs/repo-fresh-uninstall.log"
    if adb shell pm list packages "$package" | grep -Fx "package:$package"; then
        echo 'Fresh policy test requires no previous app package' >&2
        exit 1
    fi
    install "$candidate"
    verify_version "$candidate_code"
    grant_fixture_notifications
    launch repo-fresh
    python3 "$repo/scripts/extension-repo-policy-smoke.py" --mode fresh --output "$logs/repo-fresh" | tee "$logs/repo-fresh.log"
    # Also assert the app survives a denied notification permission; mark
    # this isolated fresh-install fixture as a settled user denial so the
    # asynchronous OS prompt cannot obscure the app launch assertion.
    adb shell am force-stop "$package"
    adb shell pm revoke "$package" android.permission.POST_NOTIFICATIONS
    adb shell pm set-permission-flags "$package" android.permission.POST_NOTIFICATIONS user-set user-fixed
    notification_permission false
    launch repo-fresh-notifications-denied
    notification_permission false
    echo 'PASS: fresh app launched with notifications denied'
fi
printf 'PASS: %s baseline and candidate launched after in-place Android 35 upgrade.\n' "$mode"
