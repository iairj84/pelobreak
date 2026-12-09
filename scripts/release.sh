#!/usr/bin/env bash
# Builds and signs a release. The phone app and the bike app ship separately, so a release
# carries only the app that changed:
#
#   scripts/release.sh phone   the phone app, and the bike build it carries inside it
#   scripts/release.sh ride    the bike app alone (classes, the ride screen)
#   scripts/release.sh both    one tag for both, when the change touches both
#
# Nothing here uploads: the tag and the release are a separate, deliberate step.
set -euo pipefail

SCOPE="${1:-both}"
case "$SCOPE" in
    phone | ride | both) ;;
    *)
        echo "usage: $0 [phone|ride|both]" >&2
        exit 2
        ;;
esac

# One number per release, whatever it carries: the tag names the release, and the app
# inside it takes that number. The other app keeps the number it was last given.
VERSION="0.8.33"
ALREADY_PUBLISHED_RIDE="0.8.31"

version_code() { echo "$1" | awk -F. '{printf "%d%02d%02d", $1, $2, $3}'; }
VERSION_CODE=$(version_code "$VERSION")

# A phone release still carries a bike APK. It carries the one already published, unless
# this release is about the bike, so the bike is offered nothing and keeps its classes.
if [ "$SCOPE" = ride ]; then
    RIDE_VERSION="$VERSION"
else
    RIDE_VERSION="$ALREADY_PUBLISHED_RIDE"
fi
export RIDE_VERSION
export RIDE_VERSION_CODE
RIDE_VERSION_CODE=$(version_code "$RIDE_VERSION")

export APP_VERSION="$VERSION"
export APP_VERSION_CODE="$VERSION_CODE"

# The passphrase lives on this machine only, in keystore/.pass (gitignored), unless the
# environment already carries it.
if [ -z "${PELOBREAK_KEYSTORE_PASS:-}" ] && [ -f keystore/.pass ]; then
    PELOBREAK_KEYSTORE_PASS=$(tr -d '\r\n' < keystore/.pass)
fi
: "${PELOBREAK_KEYSTORE_PASS:?set PELOBREAK_KEYSTORE_PASS, or put the passphrase in keystore/.pass}"
export PELOBREAK_KEYSTORE_PASS
export MSYS2_ARG_CONV_EXCL='*'

BT=/c/dev/build-tools/37.0.0
ZIPALIGN="$BT/zipalign.exe"
APKSIGNER="$BT/apksigner.bat"
AAPT="$BT/aapt2.exe"

cd "$(dirname "$0")/.."
mkdir -p dist

echo "== PeloBreak $VERSION ($SCOPE) =="
echo "   phone: $([ "$SCOPE" = ride ] && echo skipped || echo "$VERSION, versionCode $VERSION_CODE")"
echo "   bike:  $RIDE_VERSION, versionCode $RIDE_VERSION_CODE"

if [ "$SCOPE" != ride ]; then
    echo
    echo "== phone app =="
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

    (cd dist &&
        "$APKSIGNER" verify --print-certs "PeloBreak-$VERSION-signed.apk" | head -5 &&
        "$AAPT" dump badging "PeloBreak-$VERSION-signed.apk" |
        grep -E "^package:|^application-label:" | head -3 &&
        md5sum "PeloBreak-$VERSION-signed.apk")
    cp "dist/PeloBreak-$VERSION-signed.apk" site/public/PeloBreak.apk
fi

# The bike-side app. PeloBreak Home updates it from this release, so it is signed with the
# same key and named so the catalogue's asset pattern (^PeloBreak-Ride-.*\.apk$) finds it.
# Its own build config signs and aligns the release APK, so this only has to name it.
if [ "$SCOPE" != phone ]; then
    echo
    echo "== bike app =="
    ./gradlew :ride:assembleRelease --console=plain
    RIDE_BUILT="ride/build/outputs/apk/release/ride-release.apk"
    test -f "$RIDE_BUILT"
    rm -f "dist/PeloBreak-Ride-$VERSION.apk"
    cp "$RIDE_BUILT" "dist/PeloBreak-Ride-$VERSION.apk"
    "$AAPT" dump badging "dist/PeloBreak-Ride-$VERSION.apk" | grep -E "^package:"
    ls -l "dist/PeloBreak-Ride-$VERSION.apk"
fi

echo
case "$SCOPE" in
    phone) echo "Publish: dist/PeloBreak-$VERSION-signed.apk" ;;
    ride) echo "Publish: dist/PeloBreak-Ride-$VERSION.apk" ;;
    both) echo "Publish: dist/PeloBreak-$VERSION-signed.apk, then dist/PeloBreak-Ride-$VERSION.apk" ;;
esac
