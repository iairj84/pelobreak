# PeloBreak 0.8.24

## The update check stops refusing good downloads

Two things came out of the reports so far.

1. The check asked Android for the downloaded file's certificate with no signature flag, so
   Android returned nothing and every download looked foreign. Fixed in 0.8.23.
2. If Android still will not report a certificate for the file, the app no longer refuses the
   download. It hands the file to Android's installer, which compares the signing keys itself
   and refuses a real mismatch. A check that cannot read the certificate must not block an
   update that the installer would accept.
3. A refusal now names both keys, so the reason is visible:
   "The file says 4e340e9e78e0be12, this copy says 0fa76012affe2937."

## If Update still fails

The copy already on the phone runs the old check, and no new build can change that. Install
0.8.24 by hand once, from this release. From then on the button in the app works.

If it fails after that, the message now names the two certificates, and that says which copy
is which.

## Files

- `PeloBreak-0.8.24-signed.apk` — the phone app (`app.pelobreak`), versionCode 56.
- `PeloBreak-Ride-0.8.24.apk` — the bike app (`app.pelobreak.ride`), versionCode 824, also
  inside the phone APK.

Same signing key as 0.8.19 to 0.8.23, so it installs over any of them.
