#!/usr/bin/env bash
# Public, immutable baseline downloaded for certificate and upgrade QA.
set -euo pipefail
target="${1:?Usage: fetch-android-upgrade-baseline.sh output.apk}"
url='https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.6/TachiyomiDNP-1.9.6-release-x86_64.apk'
digest='075c70e3c90c98ce0605588624f4f73573e52256c7e550cdba372b11164904a5'
mkdir -p "$(dirname "$target")"
if [[ ! -f "$target" ]]; then
    # Write to a temporary path; never leave a partially downloaded baseline as valid.
    curl --fail --silent --show-error --location --retry 2 --max-time 180 -o "$target.part" "$url"
    printf '%s  %s\n' "$digest" "$target.part" | sha256sum --check --status
    mv "$target.part" "$target"
fi
printf '%s  %s\n' "$digest" "$target" | sha256sum --check
