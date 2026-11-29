#!/usr/bin/env bash
# Publishes the freshly built release APK to the orphan "updates" branch.
# Usage: ./publish-update.sh "What's new in this version"
set -euo pipefail
cd "$(dirname "$0")"

APK=app/build/outputs/apk/release/app-release.apk
[ -f "$APK" ] || { echo "Build first: gradle assembleRelease" >&2; exit 1; }
VERSION=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)
NOTES=${1:-"Bug fixes and improvements."}
SIZE=$(stat -c %s "$APK")

WORK=$(mktemp -d)
cp "$APK" "$WORK/WristLoad.apk"
python3 - "$VERSION" "$NOTES" "$SIZE" > "$WORK/latest.json" <<'PY'
import json, sys
print(json.dumps({"version": sys.argv[1], "notes": sys.argv[2], "apk": "WristLoad.apk", "size": int(sys.argv[3])}, indent=2))
PY

cd "$WORK"
git init -q -b updates
git add latest.json WristLoad.apk
git -c user.name="WristLoad publisher" -c user.email="Terrastronghold@users.noreply.github.com" \
    commit -q -m "WristLoad $VERSION"
git push -q -f "$(git -C "$OLDPWD" remote get-url origin)" updates:updates
echo "Published $VERSION ($SIZE bytes)"
rm -rf "$WORK"
