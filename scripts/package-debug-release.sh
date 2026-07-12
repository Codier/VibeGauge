#!/usr/bin/env bash
# Package the debug APK as a versioned .apk + .zip and (optionally) upload it to a
# GitHub release. The zip wrapper exists because some chat/gateway tools refuse to
# send .apk files directly but allow application/zip.
set -euo pipefail

VERSION="${1:?usage: package-debug-release.sh <version> e.g. v2.13}"
REPO="${REPO:-$(gh repo view --json nameWithOwner -q .nameWithOwner 2>/dev/null || echo "")}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
OUT="${OUT_DIR:-/tmp/ai-usage-gauge-releases}"
NAME="ai-usage-gauge-$VERSION"

[ -f "$APK" ] || { echo "APK not found: $APK (build first)"; exit 1; }
mkdir -p "$OUT"
cp "$APK" "$OUT/$NAME.apk"
rm -f "$OUT/$NAME.zip"
python3 -c "import zipfile,sys;z=zipfile.ZipFile('$OUT/$NAME.zip','w',zipfile.ZIP_DEFLATED);z.write('$OUT/$NAME.apk','$NAME.apk');z.close()"

# verify the APK really is inside
python3 -c "import zipfile,sys; n=zipfile.ZipFile('$OUT/$NAME.zip').namelist(); assert '$NAME.apk' in n, n; print('zip OK:', n)"

# upload to the release (requires gh auth; set REPO=owner/name to override)
if command -v gh >/dev/null && [ -n "$REPO" ]; then
  gh release upload "$VERSION" "$APK#$NAME.apk" --clobber --repo "$REPO" && echo "release asset uploaded: $NAME.apk"
fi

echo "$OUT/$NAME.zip"
