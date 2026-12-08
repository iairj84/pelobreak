# PeloBreak 0.8.23

## The in-app update works again

Tapping **Update** on the phone said:

> The update did not download. That download is not signed like this copy, so it was thrown
> away. A build signed by another key cannot install over this one.

Nothing was wrong with the build. The app asked Android for the downloaded file's details
without asking for its signatures, so Android returned none, and "no signature" was read as
"a different signature". Every download since 0.8.19 was rejected this way, whatever key
signed it.

The check now asks for the signatures, and compares the certificate Android reports for the
running app with the certificate inside the downloaded file. If they match, the update
proceeds; if they do not, it still stops with the same message.

Because the installed copy carries the old check, this one has to be installed by hand, once.
After that, Update works from inside the app.

## Files

- `PeloBreak-0.8.23-signed.apk` — the phone app (`app.pelobreak`), versionCode 55.
- `PeloBreak-Ride-0.8.23.apk` — the bike app (`app.pelobreak.ride`), versionCode 823, also
  inside the phone APK.

Same signing key as 0.8.19 to 0.8.22, so it installs over any of them.
