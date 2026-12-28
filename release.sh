#!/usr/bin/env bash
# Opt-in helper for the gated GitHub Actions release path.
# Does not create a tag, merge branches or publish APKs directly.
set -euo pipefail
if [[ "${1:-}" != --approved-release || $# -ne 2 ]]; then
    echo "Usage: $0 --approved-release vX.Y.Z" >&2
    echo "Run only after candidate review and the physical-device QA checklist in docs/RELEASE_QA.md." >&2
    exit 2
fi
tag="$2"
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
version="$(sed -nE 's/^ *const val versionName = "([^"]+)"$/\1/p' "$script_dir/buildSrc/src/main/kotlin/Dependencies.kt")"
[[ "$tag" == "v$version" ]] || { echo 'Tag must match the source version' >&2; exit 2; }
command -v gh >/dev/null || { echo 'GitHub CLI is required' >&2; exit 2; }
# A missing tag fails here: this helper never creates one.
git ls-remote --exit-code --tags https://github.com/theordinaryguy23/TachiyomiDNP.git "refs/tags/$tag" >/dev/null
gh workflow run build.yml --repo theordinaryguy23/TachiyomiDNP --ref "$tag" -f create_release=true
echo 'Release workflow requested. Monitor its signing/upgrade gates and release environment approval.'
