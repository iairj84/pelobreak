#!/usr/bin/env bash
set -euo pipefail

VERSION="0.8.24"
# The passphrase lives on this machine only, in keystore/.pass (gitignored), unless the
# environment already carries it.
if [ -z "${PELOBREAK_KEYSTORE_PASS:-}" ] && [ -f keystore/.pass ]; then
  PELOBREAK_KEYSTORE_PASS=$(tr -d '\r\n' < keystore/.pass)
fi
: "${PELOBREAK_KEYSTORE_PASS:?set PELOBREAK_KEYSTORE_PASS, or put the passphrase in keystore/.pass}"
export PELOBREAK_KEYSTORE_PASS
export MSYS2_ARG_CONV_EXCL='*'

# The phone APK carries the bike app, so its version is set before anything is built.
export RIDE_VERSION="$VERSION"
RIDE_VERSION_CODE=$(echo "$VERSION" | awk -F. '{printf "%d%02d%02d", $1, $2, $3}')
export RIDE_VERSION_CODE

BT=/c/dev/build-tools/37.0.0
ZIPALIGN="$BT/zipalign.exe"
APKSIGNER="$BT/apksigner.bat"
AAPT="$BT/aapt2.exe"

mkdir -p dist
cd "$(dirname "$0")/.."

./gradlew :app:assembleRelease --console=plain

UNSIGNED="app/build/outputs/apk/release/app-release-unsigned.apk"
test -f "$UNSIGNED"

rm -f "dist/PeloBreak-$VERSION.apk" "dist/PeloBreak-$VERSION-signed.apk"
"$ZIPALIGN" -p -f 4 "$UNSIGNED" "dist/PeloBreak-$VERSION.apk"
"$APKSIGNER" sign \
  --ks keystore/pelobreak-sideload.jks \
  --ks-key-alias pelobreak \
  --ks-pass env:PELOBREAK_KEYSTORE_PASS \
  --out "dist/PeloBreak-$VERSION-signed.apk" \
  "dist/PeloBreak-$VERSION.apk"

# The bike-side app. PeloBreak Home updates it from this release, so it is signed with the
# same key and named so the catalogue's asset pattern (^PeloBreak-Ride-.*\.apk$) finds it.
# Its own build config signs and aligns the release APK, so this only has to name it.
./gradlew :ride:assembleRelease --console=plain
RIDE_BUILT="ride/build/outputs/apk/release/ride-release.apk"
test -f "$RIDE_BUILT"
rm -f "dist/PeloBreak-Ride-$VERSION.apk"
cp "$RIDE_BUILT" "dist/PeloBreak-Ride-$VERSION.apk"

cd dist
"$APKSIGNER" verify --print-certs "PeloBreak-$VERSION-signed.apk" | head -5
"$AAPT" dump badging "PeloBreak-$VERSION-signed.apk" | grep -E "^package:|^application-label:" | head -3
ls -l "PeloBreak-$VERSION-signed.apk"
md5sum "PeloBreak-$VERSION-signed.apk"
cd ..
cp "dist/PeloBreak-$VERSION-signed.apk" site/public/PeloBreak.apk
ls -l site/public/PeloBreak.apk
