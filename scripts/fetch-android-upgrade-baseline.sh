#!/usr/bin/env bash
# Public, immutable baseline downloaded for certificate and upgrade QA.
set -euo pipefail
target="${1:?Usage: fetch-android-upgrade-baseline.sh output.apk}"
url='https://github.com/theordinaryguy23/TachiyomiDNP/releases/download/v1.9.9/TachiyomiDNP-1.9.9-release-x86_64.apk'
digest='7178f7fc855bb2feec177702a02606cbf9d510abae1d875fa04def436a152fc5'
mkdir -p "$(dirname "$target")"
if [[ ! -f "$target" ]]; then
    # Write to a temporary path; never leave a partially downloaded baseline as valid.
    curl --fail --silent --show-error --location --retry 2 --max-time 180 -o "$target.part" "$url"
    printf '%s  %s\n' "$digest" "$target.part" | sha256sum --check --status
    mv "$target.part" "$target"
fi
printf '%s  %s\n' "$digest" "$target" | sha256sum --check
