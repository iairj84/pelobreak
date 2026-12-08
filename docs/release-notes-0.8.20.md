# PeloBreak 0.8.20

Fixes the two faults found on the bike.

## The bike's sensors read again

On the original Bike the Bike screen said **Status: Unavailable** and **Bike service returned
no binder**, and cadence, output and resistance stayed at zero.

The app asked the tablet's sensor service for the Bike+ interface (`IBikeInterface`). The
original Bike (`PLTN-RB1VQ`, Android 11) does not serve that one: it answers with no binder at
all. It publishes the same readings through `IV1Interface` instead. The app now binds that
interface, registers a callback, and decodes the frame the service pushes about once a second:

- cadence in rpm,
- output in watts (the frame sends hundredths of a watt),
- the resistance the knob is at.

The protocol is not invented here. It follows OpenRide (MIT) and grupetto, which both
documented it on this tablet. `ride/src/main/assets/UPSTREAM.md` says which file is whose.

Resistance: the original Bike's knob is the only way to change it. The service has no call for
it, so the ± buttons now say that on the Bike screen instead of failing silently.

## No more "Pelojack" on the watch screens

Settings and the heart rate screen told you to open **Pelojack** on the watch. They now say
"the watch app". The footer still credits Pelojack by name, on purpose.

## Files

- `PeloBreak-0.8.20-signed.apk` — the phone app (`app.pelobreak`), versionCode 52.
- `PeloBreak-Ride-0.8.20.apk` — the bike app (`app.pelobreak.ride`), versionCode 820, also
  inside the phone APK.

0.8.20 uses the same signing key as 0.8.19, so it installs over it. A bike still on 0.8.18 or
older must uninstall first.
