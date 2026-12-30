#!/usr/bin/env bash
# Local beta release, no GitHub Actions: builds the signed APK, pushes the branch and tag, publishes the
# release (Latest, or a pre-release from 3.0 on) with .github/BETA_NOTES.md, then deletes the older beta pre-releases (their tags stay).
# Bump versionName/versionCode in app/build.gradle.kts and commit before running.
# DRY_RUN=1 ./release-beta.sh   prints the publish and delete steps without running them.
set -euo pipefail
cd "$(dirname "$0")"

run() { if [ -n "${DRY_RUN:-}" ]; then echo "[dry-run] $*"; else "$@"; fi; }

VER=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)
# 2.0 betas are the stable line: released as Latest. From 3.0 on a beta is a pre-release, for people who chose
# Beta in Settings, tagged beta-v…: apps up to 2.0-beta.43 would install any v… tag on their own, but can't read this one.
if [ "${VER%%.*}" -ge 3 ]; then TAG="beta-v$VER"; KIND=(--prerelease --latest=false); else TAG="v$VER"; KIND=(--latest); fi
[[ "$VER" == *-* ]] || { echo "versionName $VER is not a beta (no '-'); this script is for pre-releases" >&2; exit 1; }
[ -f keystore.properties ] || { echo "keystore.properties missing: refusing to publish a debug-signed APK" >&2; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "Commit or stash your changes first" >&2; exit 1; }
BRANCH=$(git branch --show-current)

bash ./gradlew assembleRelease -q
APK=app/build/outputs/apk/release/app-release.apk
SDK=${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null)}
BT=$(ls -d "${SDK:-/opt/android-sdk}"/build-tools/*/ | sort -V | tail -1)
# Capture first: grep -q closing the pipe early would make apksigner/aapt2 fail under pipefail.
CERTS=$("$BT/apksigner" verify --print-certs "$APK")
[[ "$CERTS" != *"Android Debug"* ]] || { echo "APK is debug-signed" >&2; exit 1; }
BADGING=$("$BT/aapt2" dump badging "$APK")
[[ "$BADGING" == *"versionName='$VER'"* ]] || { echo "APK versionName is not $VER" >&2; exit 1; }

OUT="$(mktemp -d)/JTV-v$VER.apk"
cp "$APK" "$OUT"
# The release page shows only this beta's notes: BETA_NOTES.md up to its "Earlier betas" part.
NOTES="$(dirname "$OUT")/notes.md"
awk '/^---$/ || /^## Earlier betas/{exit} {print}' ../.github/BETA_NOTES.md > "$NOTES"
grep -q "^## New in" "$NOTES" || { echo "No '## New in' section in BETA_NOTES.md" >&2; exit 1; }

run git push origin "$BRANCH"
run git tag "$TAG"
run git push origin "$TAG"
run gh release create "$TAG" "$OUT" --title "JTV v$VER" --notes-file "$NOTES" "${KIND[@]}" --target "$BRANCH"

# One beta at a time: delete the other beta pre-releases (same rule as build-apk.yml). Stable is never touched.
[ "${KIND[0]}" = --prerelease ] || { echo "Released $TAG"; exit 0; } # a stable release leaves the current beta alone
gh release list -L 100 --json tagName,isPrerelease -q '.[] | select(.isPrerelease) | .tagName' |
while read -r t; do
  [ "$t" = "$TAG" ] || run gh release delete "$t" --yes
done
echo "Released $TAG"
