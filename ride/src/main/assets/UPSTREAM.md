# Where this app comes from

PeloBreak Ride is a fork of [Pelojack](https://gitlab.com/jackwallner/pelojack), Jack
Wallner's MIT-licensed app (see `ride/NOTICE`).

- source: https://gitlab.com/jackwallner/pelojack
- commit: `f109ae2d589761cbbee848759153fbe7d8b30bb0`
- forked: 2026-12-08
- workouts: 21 (1 ours)

## What is still his

Everything in `ride/src/main/java/com/jackwallner/pelojack/`, the workout and program JSON
in `workouts/` and `programs/`, and the tests. The package name is unchanged so the code can
be diffed against his repository and a future upstream change applied file by file.

## What the fork removed

| Removed | Why |
|---|---|
| `game/` | The overlay that draws ride metrics on top of RuneScape or the Nanit feed. |
| `camera/` | The Nanit camera activity and its picture-in-picture test page. |
| `HOME` intent | PeloBreak Home is the bike's launcher; two apps cannot claim it. |
| `Owner.keepHome` call | Kept the class: devlink still installs and reboots, it just never pins itself as home. |

Media, devlink and the Apple Watch paths are kept. Devlink is how a build reaches a bike that
has no adb; the normal update path is PeloBreak Home reading our GitHub release, which is why
`RIDE_APP` exists in `:catalog` with this project's signing certificate.

`profile/Settings.kt` defaults `autoFollow` and `erg` to `false`: the original Bike's
resistance is a knob you turn, and the ride screen's –/+ buttons are what asks the bike to
move. Both features are still his code, so turning them on restores his behaviour.

## PeloBreak's own

`scripts/sync-workouts.sh` (pinned to the commit above; `pb-` ids are ours and never touched),
the workouts whose ids start with `pb-`, and the module's build and signing.
