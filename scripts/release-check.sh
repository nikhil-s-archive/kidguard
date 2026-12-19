#!/usr/bin/env bash
# Verifies a published GitHub release has every asset the updater / QR / site / setup scripts link to.
# Usage: scripts/release-check.sh [vX.Y.Z]   (default: version in android/gradle.properties)
# Read-only: only does HEAD requests on release asset URLs. Needs curl.
# Contract names: kidguard.apk + version.json (SHA-256 of each APK) are read by Update.kt / the parent Updater / setup
# scripts; kidguard-parent.apk and kidguard-home.apk are linked from README / website. One APK per app, nothing else.
set -euo pipefail
cd "$(dirname "$0")/.."
V=$(sed -n 's/^kg.version=//p' android/gradle.properties)
TAG=${1:-v$V}; [ "$TAG" = --legacy ] && TAG=v$V; N=${TAG#v}
REPO=$(git remote get-url origin 2>/dev/null | sed -E 's#^git@github.com:#https://github.com/#; s#\.git$##')
case "$REPO" in https://github.com/*) ;; *) REPO=https://github.com/nikhil-s-archive/kidguard ;; esac
miss=0
for f in kidguard.apk kidguard-parent.apk kidguard-home.apk kidguard-wear.apk version.json version.txt; do
  code=$(curl -s -o /dev/null -L -I -w '%{http_code}' "$REPO/releases/download/$TAG/$f" || echo 000)
  if [ "$code" = 200 ]; then echo "ok       $f"; else echo "MISSING  $f ($code)"; miss=1; fi
done
# legacy names for apps <= 0.9.48 (their updaters fetch kidguard-parent-<v>.apk + *.apk.sha256; without them the parent
# app shows "Couldn't download"): keep uploading until no such app is left. Fix: scripts/release-check.sh --legacy
if [ "${2:-}" = "--legacy" ] || [ "${1:-}" = "--legacy" ]; then
  [ "${1:-}" = "--legacy" ] && TAG=v$V && N=$V
  D=$(mktemp -d); cp build/kidguard-parent.apk "$D/kidguard-parent-$N.apk"
  (cd build && for f in kidguard-parent.apk kidguard.apk kidguard-home.apk; do shasum -a 256 $f > "$D/$f.sha256"; done)
  gh release upload "$TAG" "$D"/* --clobber; rm -rf "$D"
fi
for f in "kidguard-parent-$N.apk" kidguard-parent.apk.sha256 kidguard.apk.sha256 kidguard-home.apk.sha256; do
  code=$(curl -s -o /dev/null -L -I -w '%{http_code}' "$REPO/releases/download/$TAG/$f" || echo 000)
  if [ "$code" = 200 ]; then echo "ok       $f (legacy)"; else echo "MISSING  $f (legacy, run: scripts/release-check.sh --legacy)"; miss=1; fi
done
# version.json and version.txt on the release must be this tag's (a failed build once left the previous one there: 0.9.66)
GOT=$(curl -s -L "$REPO/releases/download/$TAG/version.json" | sed -nE 's/.*"version": *"([^"]+)".*/\1/p')
if [ "$GOT" = "$N" ]; then echo "ok       version.json = $N"; else echo "WRONG    version.json says ${GOT:-?}, tag is $N (rebuild + gh release upload --clobber)"; miss=1; fi
TXT=$(curl -s -L "$REPO/releases/download/$TAG/version.txt" | tr -d '[:space:]' | sed 's/^v//')
if [ "$TXT" = "$N" ]; then echo "ok       version.txt = $N"; else echo "WRONG    version.txt says ${TXT:-?}, tag is $N (rebuild + gh release upload --clobber)"; miss=1; fi
# the tag must also be the "latest" release (updater, QR and site use /releases)
LATEST=$(curl -s -o /dev/null -L -w '%{url_effective}' "$REPO/releases/latest" || true)
case "$LATEST" in */tag/"$TAG") echo "ok       latest = $TAG" ;; *) echo "WARN     latest is ${LATEST##*/}, not $TAG"; miss=1 ;; esac
exit $miss
