# PeloBreak Home 1.6

PeloBreak Home for the bike. The phone app stays at 0.8.38.

## Self-update

PeloBreak Home now checks GitHub for newer PeloBreak Home builds, like it does
for PeloBreak Ride. The update card shows the Home version from the file name
`PeloBreak-Home-<version>.apk`.

The phone app no longer takes a PeloBreak Home or PeloBreak Ride file for a
phone update.

## One-time install

Home 1.5 does not check for its own updates. Install 1.6 once by adb:

    adb install -r PeloBreak-Home-1.6.apk

After that, Home offers its own updates from the GitHub release.

The phone app's bundled Home file is now 1.6. The next phone release will
carry it.
