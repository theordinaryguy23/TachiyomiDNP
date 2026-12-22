#!/bin/bash
# GitHub Release Script for TachiyomiDNP
# Usage: ./release.sh <version> <apk_path>

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERSION="${1:-}"
if [ -z "$VERSION" ]; then
    VERSION_NAME=$(grep -oE 'versionName = "[^"]+"' "${SCRIPT_DIR}/buildSrc/src/main/kotlin/Dependencies.kt" | cut -d'"' -f2)
    VERSION="v${VERSION_NAME}"
fi
CLEAN_VERSION="${VERSION#v}"
APK_PATH="${2:-${SCRIPT_DIR}/app/build/outputs/apk/standard/release/TachiyomiDNP-${CLEAN_VERSION}-release-arm64-v8a.apk}"
REPO="theordinaryguy23/TachiyomiDNP"
TAG="${VERSION}"

if [ -z "${GITHUB_TOKEN:-}" ]; then
    echo "ERROR: GITHUB_TOKEN environment variable is not set"
    exit 1
fi

echo "=== TachiyomiDNP Release Script ==="
echo "Version: ${VERSION}"
echo "APK: ${APK_PATH}"
echo ""

# Check if APK exists
if [ ! -f "$APK_PATH" ]; then
    echo "ERROR: APK not found at ${APK_PATH}"
    exit 1
fi

APK_SIZE=$(du -h "$APK_PATH" | cut -f1)
echo "APK size: ${APK_SIZE}"

# Rename APK with version
APK_DIR=$(dirname "$APK_PATH")
APK_NAME="TachiyomiDNP-${CLEAN_VERSION}-release-arm64-v8a.apk"
APK_RENAMED="${APK_DIR}/${APK_NAME}"
if [ "$APK_PATH" != "$APK_RENAMED" ]; then
    cp "$APK_PATH" "$APK_RENAMED"
    echo "Copied APK to: ${APK_NAME}"
fi

# Create GitHub release using API
echo ""
echo "Creating GitHub release ${TAG}..."

# Create release
RELEASE_RESPONSE=$(curl -sS --fail-with-body -X POST \
    -H "Authorization: token ${GITHUB_TOKEN}" \
    -H "Accept: application/vnd.github.v3+json" \
    "https://api.github.com/repos/${REPO}/releases" \
    -d "{
        \"tag_name\": \"${TAG}\",
        \"name\": \"TachiyomiDNP ${VERSION}\",
        \"body\": \"## TachiyomiDNP ${VERSION}\\n\\n### Changes\\n- See CHANGELOG.md for details\\n\\n### APK\\n- arm64-v8a: ${APK_NAME} (${APK_SIZE})\\n\\n### Minimum Requirements\\n- Android 8.0 (API 26)+\\n- 2 GB RAM\\n- ARM64/ARMv7/x86/x86_64\",
        \"draft\": false,
        \"prerelease\": false
    }")

RELEASE_ID=$(echo "$RELEASE_RESPONSE" | python3 -c "import sys, json; print(json.load(sys.stdin).get('id', ''))" 2>/dev/null)

if [ -z "$RELEASE_ID" ]; then
    echo "ERROR: Failed to create release"
    echo "$RELEASE_RESPONSE"
    exit 1
fi

echo "Release created: ID ${RELEASE_ID}"

# Upload APK
echo "Uploading APK..."
UPLOAD_URL="https://uploads.github.com/repos/${REPO}/releases/${RELEASE_ID}/assets?name=${APK_NAME}"

curl -sS --fail-with-body -X POST \
    -H "Authorization: token ${GITHUB_TOKEN}" \
    -H "Content-Type: application/vnd.android.package-archive" \
    --data-binary @"${APK_RENAMED}" \
    "${UPLOAD_URL}" > /dev/null

echo ""
echo "=== Release Complete ==="
echo "URL: https://github.com/${REPO}/releases/tag/${TAG}"
