# PeloBreak 0.8.26

## The bike's class library goes from 21 to 76

Fifty-five new classes ship inside PeloBreak Ride, so the bike does not need a network to
find them. They are ours (`pb-` ids), so `scripts/sync-workouts.sh` never touches them.

| Category | New |
|---|---|
| Power Zone | 15 |
| Interval | 10 |
| Climb | 10 |
| Endurance | 10 |
| Cool Down | 5 |
| Warm Up | 5 |

The library is now 76 classes: 20 of Jack Wallner's, 56 ours.

## Two kinds of class, and the file says which

- A **Power Zone** class names a zone (`zone: 1` to `7`) or a share of FTP. The target is a
  watt range, and the rider turns the knob until the output sits in it. Cadence is a hint.
- A **Resistance** class names knob numbers (`resistance: [48, 53]`). The target is the number.

No class carries both, because the watt target would hide the resistance number.

## What to know before riding them

- The 15 Power Zone classes use the FTP in Settings, which is 150 W until you set it. Ride
  `ftp-test-30` or type your own number, or the watt ranges will be wrong for you.
- None of the 55 new classes has a video. The seven Scenic classes still do; they show a
  video icon on their card.
- No program points at the new classes yet, so the Programs tab still lists the same three.

## Files

- `PeloBreak-0.8.26-signed.apk` — the phone app (`app.pelobreak`), versionCode 58. It
  carries the bike app, so installing it also sends PeloBreak Ride 0.8.26 to the bike.
- `PeloBreak-Ride-0.8.26.apk` — the bike app (`app.pelobreak.ride`), versionCode 826.

Same signing key as 0.8.19 to 0.8.25, so it installs over any of them. PeloBreak Home finds
the ride APK in this release on its next check (at most once every twelve hours) and shows
the update card.
