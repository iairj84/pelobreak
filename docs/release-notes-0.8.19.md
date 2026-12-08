# PeloBreak 0.8.19

## Read this first: uninstall the old copy

0.8.19 is signed with a new key. Android refuses to install an app over one that is signed
with a different key, so an older PeloBreak will not update. Uninstall first, then install
0.8.19 fresh:

1. On the **phone**, uninstall `PeloBreak`.
2. On the **bike**, uninstall `PeloBreak Home` and `PeloBreak Ride`.
3. Install `PeloBreak-0.8.19-signed.apk` on the phone, or download `PeloBreak.apk` from the
   site, and run setup again.

The uninstall removes the phone's saved pairings and settings. The bike's own data stays.

From 0.8.19 on, the key is backed up with its passphrase beside it, so this should not
happen again.

## New: PeloBreak Ride, the class app for the bike's screen

The phone now carries a second app and sends it to the bike, the same way it sends the home
screen: **Apps → The class app → Send PeloBreak Ride to the bike**.

PeloBreak Ride is a fork of [Pelojack](https://gitlab.com/jackwallner/pelojack) by Jack
Wallner, used under the MIT licence:

- 21 classes and 3 programs, with each segment's resistance, cadence and power targets.
- Live cadence, resistance, power, heart rate, speed, distance and calories.
- The resistance is yours to turn. The `–` and `+` buttons (and `–5`/`+5`) ask the bike to
  move, and auto-follow and ERG are off by default, because the original Bike's knob is a
  knob.
- Music controls, the Apple Watch and Bluetooth strap link, ride history, records, charts,
  the class builder, programs, and the FTP test.
- PeloBreak Home updates it from this project's releases, like the other apps on the bike.

## Music: Square replaces SimpMusic

[Square](https://github.com/Lelonio/Square) takes SimpMusic's place in the catalogue: an
open-source YouTube Music client with search, playlists, downloads and lyrics. Its download
is checked against the author's signing certificate before it is installed.

## Fixes

- The release script now builds and signs both apps, and names the bike build
  `PeloBreak-Ride-<version>.apk` so the catalogue can find it.
- The bike app's version follows the release version, so PeloBreak Home compares it
  correctly.

## Files

- `PeloBreak-0.8.19-signed.apk` — the phone app (`app.pelobreak`), versionCode 51.
- `PeloBreak-Ride-0.8.19.apk` — the bike app (`app.pelobreak.ride`), versionCode 819, also
  inside the phone APK.
