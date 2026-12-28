#!/usr/bin/env bash
# Verify release package identity, version, actual APK signature and signer continuity.
set -euo pipefail
directory="${1:?Usage: verify-release-apks.sh apk-directory verified-v1.9.6.apk}"
baseline="${2:?Usage: verify-release-apks.sh apk-directory verified-v1.9.6.apk}"
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="$(sed -nE 's/^ *const val versionName = "([^"]+)"$/\1/p' "$repo/buildSrc/src/main/kotlin/Dependencies.kt")"
code="$(sed -nE 's/^ *const val versionCode = ([0-9]+)$/\1/p' "$repo/buildSrc/src/main/kotlin/Dependencies.kt")"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$sdk" && -d "$sdk/build-tools" ]] || { echo 'Android SDK build-tools are required' >&2; exit 1; }
apksigner="$(find "$sdk/build-tools" -mindepth 2 -maxdepth 2 -type f -name apksigner | sort -V | tail -n 1)"
[[ -x "$apksigner" ]] || { echo 'apksigner not found' >&2; exit 1; }
aapt="$(dirname "$apksigner")/aapt"
[[ -x "$aapt" ]] || { echo 'aapt not found alongside apksigner' >&2; exit 1; }

# Refuse another APK as a signing baseline, even if it has the same filename.
printf '%s  %s\n' '075c70e3c90c98ce0605588624f4f73573e52256c7e550cdba372b11164904a5' "$baseline" | sha256sum --check --status

certificate() {
    local report digest
    report="$("$apksigner" verify --print-certs "$1")" || return 1
    digest="$(printf '%s\n' "$report" | sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$/\1/p')"
    [[ "$digest" =~ ^[0-9a-fA-F]{64}$ ]] || {
        echo "Expected exactly one verified APK signer: $1" >&2
        return 1
    }
    printf '%s\n' "${digest,,}"
}

expected="$(certificate "$baseline")"
[[ -n "$expected" ]]
shopt -s nullglob
all=("$directory"/*.apk)
[[ "${#all[@]}" -eq 5 ]] || { echo "Expected 5 release APKs, found ${#all[@]}" >&2; exit 1; }
for abi in arm64-v8a armeabi-v7a x86 x86_64 universal; do
    apk="$directory/TachiyomiDNP-$version-release-$abi.apk"
    [[ -s "$apk" ]] || { echo "Missing APK: $apk" >&2; exit 1; }
    [[ "$(certificate "$apk")" == "$expected" ]] || {
        echo "APK signer does not match published v1.9.6: $apk" >&2
        exit 1
    }
    package="$("$aapt" dump badging "$apk" | sed -n '1p')"
    [[ "$package" == *"name='eu.kanade.tachiyomi.dnp'"* &&
       "$package" == *"versionCode='$code'"* &&
       "$package" == *"versionName='$version'"* ]] || {
        echo "Unexpected package/version in $apk" >&2
        exit 1
    }
    python3 - "$apk" "$abi" <<'PY'
import sys
from zipfile import ZipFile
with ZipFile(sys.argv[1]) as apk:
    native_abis = {name.split("/")[1] for name in apk.namelist()
                   if name.startswith("lib/") and name.endswith(".so") and len(name.split("/")) > 2}
expected = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"} if sys.argv[2] == "universal" else {sys.argv[2]}
if native_abis != expected:
    raise SystemExit(f"Unexpected native ABI set in {sys.argv[1]}: {native_abis!r}; expected {expected!r}")
PY
    printf 'Verified %s: production signer, version %s (%s), native ABI %s\n' "$(basename "$apk")" "$version" "$code" "$abi"
done
