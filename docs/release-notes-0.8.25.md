# PeloBreak 0.8.25

## The app stops checking the certificate; Android decides

The update flow compared the downloaded file's signing certificate with the app's own. That
check blocked good downloads three times, so it is gone.

What the app still does before offering the file:

- reads the package name, so the file is a PeloBreak build;
- reads the version number, so it is newer than this copy.

What it no longer does: read or compare any certificate.

The file now goes to Android's installer as an install session. Android compares the signing
keys itself. If it refuses, the app shows Android's own words on the card, so the reason is
visible instead of a rewrite by us.

## Files

- `PeloBreak-0.8.25-signed.apk` — the phone app (`app.pelobreak`), versionCode 57.
- `PeloBreak-Ride-0.8.25.apk` — the bike app (`app.pelobreak.ride`), versionCode 825, also
  inside the phone APK.

Same signing key as 0.8.19 to 0.8.24, so it installs over any of them.
