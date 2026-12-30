#!/usr/bin/env bash
# CI-only signed package upgrade against immutable production releases. No uninstall/clear-data.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && -n "${RUNNER_TEMP:-}" ]] || { echo "CI-only" >&2; exit 2; }
version="${1:?legacy version}"; mode="${2:?explicit or implicit}"; native_repo="${3:?true/false}"; candidate="${4:?candidate APK}"
[[ "$version" =~ ^1\.9\.[0-9]$ && "$mode" =~ ^(explicit|implicit)$ && "$native_repo" =~ ^(true|false)$ ]]
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo"
logs="$RUNNER_TEMP/legacy-upgrade"
mkdir -p "$logs"
baseline="$RUNNER_TEMP/legacy-baseline.apk"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$sdk" && -r /dev/kvm && -w /dev/kvm ]]
export PATH="$sdk/emulator:$sdk/platform-tools:$sdk/cmdline-tools/latest/bin:$PATH"
export ANDROID_SERIAL=emulator-5554
export ANDROID_AVD_HOME="$logs/avd"
mkdir -p "$ANDROID_AVD_HOME"

pin=$(jq -er --arg v "$version" '.[$v].sha256' qa/legacy-release-pins.json)
url=$(jq -er --arg v "$version" '.[$v].url' qa/legacy-release-pins.json)
source_code=$(jq -er --arg v "$version" '.[$v].versionCode' qa/legacy-release-pins.json)
candidate_pin=$(jq -er '.x86_64_sha256' qa/legacy-upgrade-input.json)
printf '%s  %s\n' "$candidate_pin" "$candidate" | sha256sum --check
curl --fail --silent --show-error --location --retry 2 --max-time 300 -o "$baseline" "$url"
printf '%s  %s\n' "$pin" "$baseline" | sha256sum --check

apksigner="$(find "$sdk/build-tools" -type f -name apksigner | sort -V | tail -1)"
aapt="$(dirname "$apksigner")/aapt"
[[ -x "$apksigner" && -x "$aapt" ]]
for label in baseline candidate; do
    if [[ "$label" == baseline ]]; then apk="$baseline"; else apk="$candidate"; fi
    "$apksigner" verify --verbose --print-certs "$apk" >"$logs/$label-signer.log"
    python3 scripts/parse-apk-signer.py <"$logs/$label-signer.log" >"$logs/$label-cert.log"
    "$aapt" dump badging "$apk" >"$logs/$label-badging.log"
done
cmp "$logs/baseline-cert.log" "$logs/candidate-cert.log" || { echo "SIGNATURE_MISMATCH" >&2; exit 1; }
# Validate actual manifest identity and version. The immutable release's real
# numeric code is authoritative even if the historical source tag differs.
code=$(sed -nE "s/^package: name='eu\\.kanade\\.tachiyomi\\.dnp' versionCode='([0-9]+)' versionName='$version'.*/\1/p" "$logs/baseline-badging.log")
[[ "$code" =~ ^[0-9]+$ ]] && (( code < 129 )) ||
    { echo "BASELINE_MANIFEST_MISMATCH" >&2; exit 1; }
if [[ "$code" != "$source_code" ]]; then
    echo "Historical manifest discrepancy: $version source tag code $source_code, immutable APK code $code" | tee "$logs/historical-code-discrepancy.log"
fi
grep -Eq "^package: name='eu\.kanade\.tachiyomi\.dnp' versionCode='129' versionName='2\.0\.0'" "$logs/candidate-badging.log" ||
    { echo "CANDIDATE_MANIFEST_MISMATCH" >&2; exit 1; }
echo "PASS APK SHA256, signer and manifest identity ($version code $code -> 2.0.0 code 129)"

adb start-server
if adb devices | awk '$1=="emulator-5554"{found=1} END{exit !found}'; then
    echo "Refusing occupied emulator port" >&2; exit 1
fi
image='system-images;android-35;google_apis;x86_64'
sdkmanager --install "$image"
printf 'no\n' | avdmanager create avd --force --name legacy-upgrade -k "$image"
emulator -avd legacy-upgrade -port 5554 -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect >"$logs/emulator.log" 2>&1 &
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
for ((attempt=0; attempt<150; attempt++)); do
    if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then ready=true; break; fi
    sleep 2
done
[[ "$ready" == true ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
# The image is a disposable Google APIs userdebug emulator, never a physical device.
# Production APKs are non-debuggable, so root ADB is used solely for synthetic fixtures.
adb root
timeout 60 adb wait-for-device
[[ "$(adb shell id -u | tr -d '\r')" == 0 ]] || { echo "EMU_ROOT_UNAVAILABLE" >&2; exit 1; }
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
# Check that no default external network remains; independently block all non-loopback egress.
adb shell iptables -I OUTPUT 1 '!' -o lo -j REJECT
adb shell ip6tables -I OUTPUT 1 '!' -o lo -j REJECT
adb shell iptables -C OUTPUT '!' -o lo -j REJECT
adb shell ip6tables -C OUTPUT '!' -o lo -j REJECT
adb shell input keyevent 82
python3 scripts/legacy-upgrade-fixture.py "$baseline" "$candidate" "$version" "$code" "$mode" "$native_repo" "$logs" | tee "$logs/result.log"
