# PeloBreak 0.8.27

## The phone app can install its own update again

0.8.25 and 0.8.26 handed Android's installer a signing answer that Android 12 and later
refuse to fill in, so every tap on Install on the phone ended with:

> The install did not start. The commit() status receiver should come from a mutable
> PendingIntent.

The answer is now a mutable one, on the versions of Android that ask for it. Android's own
"Do you want to update this app?" screen appears, and its answer comes back to the card.

The same pattern was already correct in PeloBreak Home and in the bike's devlink installer,
which is why the launcher could update the bike while the phone could not update itself.

## The two apps now release apart

`scripts/release.sh` takes the app to build: `phone`, `ride`, or `both`. A release carries
only the app that changed, so this one has no bike APK in it. The phone APK still carries a
copy of PeloBreak Ride, but it is 0.8.26, the build the bike already has.

A bike-only release will carry no phone APK. The phone app's checker skips files with "Ride"
in the name and stays quiet, so a class release will not send the phone an update card.

## Files

- `PeloBreak-0.8.27-signed.apk` — the phone app (`app.pelobreak`), versionCode 827. It
  installs over 0.8.19 to 0.8.26; the signing key has not changed.
- No bike APK. PeloBreak Ride stays at 0.8.26, with its 76 classes.
