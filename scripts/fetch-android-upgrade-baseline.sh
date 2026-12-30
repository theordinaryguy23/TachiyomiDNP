#!/usr/bin/env bash
# Public, immutable baseline downloaded for certificate and upgrade QA.
set -euo pipefail
target="${1:?Usage: fetch-android-upgrade-baseline.sh output.apk}"
url='https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v2.0.0/TachiyomiDNP-2.0.0-release-x86_64.apk'
digest='f72bcae49cd1b0e33549c1e65761fe1ed968dc43be1d50e0c18eddff0c9e3ba9'
mkdir -p "$(dirname "$target")"
if [[ ! -f "$target" ]]; then
    # Write to a temporary path; never leave a partially downloaded baseline as valid.
    curl --fail --silent --show-error --location --retry 2 --max-time 180 -o "$target.part" "$url"
    printf '%s  %s\n' "$digest" "$target.part" | sha256sum --check --status
    mv "$target.part" "$target"
fi
printf '%s  %s\n' "$digest" "$target" | sha256sum --check
