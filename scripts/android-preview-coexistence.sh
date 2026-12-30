#!/usr/bin/env bash
# CI-only. No production device, no personal data, no uninstall or clear-data operations.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo "This test requires a disposable CI emulator"; exit 1; }
baseline="${1:?baseline APK required}"
preview="${2:?preview APK required}"
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
base='eu.kanade.tachiyomi.dnp'
candidate="$base.preview"
logs="${RUNNER_TEMP:?}/preview-coexist"
mkdir -p "$logs"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:?}}"
export PATH="$sdk/emulator:$sdk/platform-tools:$sdk/cmdline-tools/latest/bin:$PATH"
export ANDROID_AVD_HOME="$logs/avd"
mkdir -p "$ANDROID_AVD_HOME"
export ANDROID_SERIAL=emulator-5554
adb start-server
if adb devices | grep -q '^emulator-5554[[:space:]]'; then echo "Port occupied"; exit 1; fi
[[ -r /dev/kvm && -w /dev/kvm ]]
image='system-images;android-35;google_apis;x86_64'
sdkmanager --install "$image"
printf 'no\n' | avdmanager create avd --force --name preview-coexist -k "$image"
emulator -avd preview-coexist -port 5554 -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect >"$logs/emulator.log" 2>&1 &
emu_pid=$!
cleanup() {
    if kill -0 "$emu_pid" 2>/dev/null; then
        adb logcat -d >"$logs/logcat.log" 2>/dev/null || true
        adb emu kill >/dev/null 2>&1 || true
    fi
    kill "$emu_pid" 2>/dev/null || true
}
trap cleanup EXIT
timeout 300 adb wait-for-device
ready=false
for ((i=0; i<150; i++)); do
    if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then ready=true; break; fi
    sleep 2
done
[[ "$ready" == true ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
adb shell input keyevent 82
adb shell svc wifi disable
adb shell svc data disable
adb root
timeout 60 adb wait-for-device
[[ "$(adb shell id -u | tr -d '\r')" == 0 ]]
launch() {
    local pkg="$1"
    adb logcat -b crash -c
    adb shell am start -W -n "$pkg/eu.kanade.tachiyomi.ui.main.MainActivity" | tee "$logs/$pkg-start.log"
    grep -F "Status: ok" "$logs/$pkg-start.log"
    sleep 10
    adb shell pidof "$pkg" | grep -Eq '[0-9]+'
    adb logcat -b crash -d > "$logs/$pkg-crash.log"
    ! grep -F "Process: $pkg," "$logs/$pkg-crash.log"
}
for pkg in "$base" "$candidate"; do
    if adb shell pm path "$pkg" | grep -q '^package:'; then echo "Preexisting package $pkg"; exit 1; fi
done
adb install --no-streaming "$baseline" | tee "$logs/baseline-install.log"
grep -F Success "$logs/baseline-install.log"
adb shell dumpsys package "$base" | grep -E 'versionCode=128([[:space:]]|$)'
launch "$base"
adb shell am force-stop "$base"
# Snapshot official production schema; seed only this disposable emulator.
root="/data/user/0/$base"
adb shell -T cat "$root/databases/tachiyomi.db" > "$logs/baseline-fixture.db"
if adb shell test -s "$root/databases/tachiyomi.db-wal"; then
    adb shell -T cat "$root/databases/tachiyomi.db-wal" > "$logs/baseline-fixture.db-wal"
fi
python3 "$repo/scripts/upgrade-library-fixture.py" seed "$logs/baseline-fixture.db" | tee "$logs/fixture-seed.log"
uidgid="$(adb shell stat -c '%u:%g' "$root/databases/tachiyomi.db" | tr -d '\r')"
[[ "$uidgid" =~ ^[0-9]+:[0-9]+$ ]]
adb shell -T "cat > '$root/databases/ci-fixture.db'" < "$logs/baseline-fixture.db"
expected="$(sha256sum "$logs/baseline-fixture.db" | cut -d' ' -f1)"
actual="$(adb shell sha256sum "$root/databases/ci-fixture.db" | cut -d' ' -f1)"
[[ "$actual" == "$expected" ]]
adb shell "chown '$uidgid' '$root/databases/ci-fixture.db' && chmod 600 '$root/databases/ci-fixture.db' && mv -f '$root/databases/ci-fixture.db' '$root/databases/tachiyomi.db' && restorecon '$root/databases/tachiyomi.db' && rm -f '$root/databases/tachiyomi.db-wal' '$root/databases/tachiyomi.db-shm'"
adb shell "mkdir -p '$root/shared_prefs' /sdcard/TachiyomiDNP/downloads /sdcard/Tachiyomi/local; echo baseline-only > '$root/files/ci-preview-sentinel'; echo baseline-only > /sdcard/TachiyomiDNP/downloads/ci-preview-sentinel.txt; echo legacy-only > /sdcard/Tachiyomi/local/ci-preview-sentinel.txt"
hash_baseline() {
    adb shell "find '$root/databases' '$root/shared_prefs' -type f -print | sort | while read -r f; do sha256sum \"\$f\"; done; sha256sum '$root/files/ci-preview-sentinel' /sdcard/TachiyomiDNP/downloads/ci-preview-sentinel.txt /sdcard/Tachiyomi/local/ci-preview-sentinel.txt" | tr -d '\r'
}
hash_baseline > "$logs/baseline-before.sha256"
[[ -s "$logs/baseline-before.sha256" ]]
adb install --no-streaming "$preview" | tee "$logs/preview-install.log"
grep -F Success "$logs/preview-install.log"
launch "$candidate"
adb exec-out screencap -p > "$logs/preview-launch.png"
python3 "$repo/scripts/preview-browse-menu-smoke.py" "$logs"
adb shell am force-stop "$candidate"
adb shell pm path "$base" | grep '^package:'
adb shell pm path "$candidate" | grep '^package:'
adb shell dumpsys package "$candidate" > "$logs/preview-package.log"
grep -F "dataDir=/data/user/0/$candidate" "$logs/preview-package.log"
adb shell test -d "/sdcard/Android/data/$candidate/files/downloads"
adb shell test -d "/sdcard/Android/data/$candidate/files/backups"
adb shell test -s "/data/user/0/$candidate/databases/tachiyomi.db"
adb shell test ! -e "/data/user/0/$candidate/files/ci-preview-sentinel"
adb shell "echo preview-only > /sdcard/Android/data/$candidate/files/downloads/ci-preview-only.txt"
adb shell test ! -e /sdcard/TachiyomiDNP/downloads/ci-preview-only.txt
# The official baseline must not have changed while the Preview ran.
hash_baseline > "$logs/baseline-after.sha256"
diff -u "$logs/baseline-before.sha256" "$logs/baseline-after.sha256"
adb shell -T cat "$root/databases/tachiyomi.db" > "$logs/baseline-readback.db"
python3 "$repo/scripts/upgrade-library-fixture.py" verify "$logs/baseline-readback.db" | tee "$logs/fixture-verified.log"
echo 'PASS: signed v1.9.9 and isolated preview coexist; synthetic baseline database/preferences/shared files unchanged.'
