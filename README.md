# PeloBreak

Setup for a Peloton bike from an Android phone — no Windows or Mac in the middle.

PeloBreak talks to the bike's tablet over ADB on your own Wi-Fi, installs the
community apps you pick, and keeps a way back. Nothing is rooted, and every
change it makes can be undone from the last screen.

It is an independent tool. It is not made by or endorsed by Peloton.

![A Peloton bike's app drawer after setup: OpenRide, Grupetto, NewPipe, DuckDuckGo, Square, F-Droid, Aurora Store, Brave, Camera and the home screen](docs/bike-launcher.png)

The bike's own app drawer once the setup is done — 25 apps on this one, captured from the bike itself. Two
of those tiles are home screens: the launcher this bike was set up with, and
PeloBreak Home, which answers Home now. The older one sits there unused until it
is removed, and **Check my bike** offers to take it away.

## What it does

- **Opens the door on older bikes.** The original Bike and Bike+ have no
  pairing-code screen. Plug a USB-C to micro-USB *data* cable from the phone into
  the bike — the one thing you have to buy, see Requirements — and PeloBreak
  switches Wi-Fi debugging on by itself, signing with the same key it later uses
  over Wi-Fi, so the bike approves this phone once. Wi-Fi
  mode is a setting Android drops when the bike reboots; after the first working
  Wi-Fi connection PeloBreak asks the bike to keep its plain port and the Connect
  screen says whether it agreed. If it refused, repeat the cable step after a
  restart. A computer running `adb tcpip 5555` is the fallback, and the app shows
  those commands on the same screen.
- **One tap does the setup.** **Set up my bike** installs OpenRide and Grupetto,
  pauses Peloton's update services, and turns Peloton's app off when the bike
  already starts into another launcher — and leaves it on, with one sentence
  saying why, when it doesn't. Every change is undoable from the last screen.
- **Finds the bike by itself.** Opening the connect screen starts the scan, a
  lone bike connects without a tap, and a bike set up before is tried straight
  away. Only Peloton tablets are listed, and no port or code is typed unless the
  bike asks for one. The plain debugging port (5555) is
  checked and tried before anything else on every attempt, whatever was tapped:
  that route asks for one Allow tap on the bike and never for a code. The six
  digits appear only when that port is off, which is Android 11's
  wireless-debugging default, and its pairing port is discovered for you — the
  pairing panel points at the cable step for riders who would rather switch 5555
  on once than type a code.
- **Installs apps.** Downloads each release to the phone and hands it to the
  bike, verifying with `pm path` that it actually landed. Before a batch it turns
  the bike's “Verify apps over USB” check off and reads the setting back, because
  on some bikes that verifier refuses every sideload; a build refused because an
  older copy is signed with another key is offered as remove-and-reinstall, and a
  single app that fails no longer stops the rest of the batch. Catalog: OpenRide,
  Grupetto, Square, DuckDuckGo, F-Droid, NewPipe, Aurora Store.
- **Turns Peloton's app off, safely.** The stock member app holds the sensor
  stream, so OpenRide and Grupetto read zero while it runs. PeloBreak refuses to
  disable it until something other than Peloton's app answers Home, and can hand
  Home to its own home screen from inside the app: a clock and one tile per app,
  with its own background, so a bike never starts on an empty page.
- **Pauses updates.** The one tap disables Peloton's updater/OTA packages so a
  firmware push can't undo the setup, and the last screen lists them so any of them
  can be left alone. They stay paused until you undo it: while they are off, the bike
  gets no security or feature updates from Peloton.
- **Checks itself.** **Check my bike**, on the Connect screen, reads the bike and
  says what a finished setup still has in place: whether the connection survives a
  restart, OpenRide and Grupetto and their versions, the paused update services,
  Peloton's app, and which launcher answers Home. **Fix what's broken** changes
  only the lines it marked — the check itself only reads, and a bike that is fine
  is left alone.
- **Restores.** Re-enables everything it disabled, takes back the plain debugging
  port, and puts the bike's home screen back — reading the bike's own state, so it
  also undoes a setup made from another phone or from this one before its data was
  cleared. Apps stay where they are unless you tick them to be removed.

## Requirements

- An Android 8.0+ phone.
- A bike tablet with developer options reachable. A newer bike — the kind that
  shows a pairing code (Android 11 and later) — needs nothing else, and skips the
  cable entirely.
- For an older bike, one with no pairing screen, a USB-C to micro-USB **data**
  cable. Nearly nobody already owns one, and a charge-only cable will not work:
  the phone has to be able to act as the USB host. Buy one before you start, not
  halfway through. The cable this was tested with — USB-C to micro-B,
  data-capable — is [here](https://a.co/d/0bVgPLP3); that is a shortened product
  link, and any other data cable with those ends does the same job. A computer
  running platform tools is an acceptable substitute for the cable step.
- Phone and bike on the same network, bike awake.

## What it changes on the bike

PeloBreak is unofficial, and it changes a bike you own. This is the whole list:

- The apps you pick are installed. Each download is checked against the package
  name and signing certificate pinned for it before it leaves the phone.
- Peloton's update services are paused, and Peloton's app is switched off when the
  bike already starts into another launcher. It is left on otherwise.
- The bike is asked to keep its plain debugging port (`persist.adb.tcp.port 5555`).
  That one is lasting: after it, anything on the same network can reach the port
  and ask the bike for debugging, on shared Wi-Fi as well as at home. **Undo
  everything** clears it, and the Connect screen has a button that does only that.
- While an install runs, the bike's “Verify apps over USB” check is off; it is put
  back when the batch finishes. On some bikes that verifier is the only thing
  refusing every sideload, which is why it is turned off at all.
- PeloBreak Home is installed, and the bike's Home is handed to it, only when the
  bike has nowhere else to start.

A future Peloton update can put any of it back the way it was; **Check my bike**
says what is still in place.

## Install

Download `PeloBreak.apk` from the [latest release](../../releases/latest) and
open it on the phone. Android will ask you to allow installs from that source;
that warning is expected for a sideloaded build.

After that, updates arrive in the app: on launch PeloBreak asks GitHub for the
newest release, and if it is newer it offers **Update** — download, then
**Install** — and Android's installer takes over. The phone needs to allow
installs from PeloBreak once.

If you installed a preview build from before v0.4.4, uninstall it first — those
were signed with a different key, and Android will not update across keys.

An install from before the rename (Freewheel, up to v0.8.9) does not update to
PeloBreak either: the app id changed with the name in v0.8.10, and Android reads a
new id as a new app. Set PeloBreak up first, then uninstall Freewheel — the bike
keeps its setup, and **Check my bike** finds what is still in place.

## Build

Requires JDK 21, Android SDK platform 37.2, build-tools 37.0.0, and
`PELOBREAK_KEYSTORE_PASS` in the environment.

The phone app and the bike app release apart, so the script takes the app to build:

```sh
PELOBREAK_KEYSTORE_PASS=… ./scripts/release.sh phone   # the phone app
PELOBREAK_KEYSTORE_PASS=… ./scripts/release.sh ride    # the bike app alone
PELOBREAK_KEYSTORE_PASS=… ./scripts/release.sh both    # a change that touches both
```

By hand, that is:

```sh
./gradlew :app:assembleRelease
zipalign -f -p 4 app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
apksigner sign --ks keystore/pelobreak-sideload.jks --ks-key-alias pelobreak \
  --ks-pass env:PELOBREAK_KEYSTORE_PASS --key-pass env:PELOBREAK_KEYSTORE_PASS \
  --out dist/PeloBreak-<version>.apk aligned.apk

# The repository keeps one copy of the APK: the one the download site serves.
cp dist/PeloBreak-<version>.apk site/public/PeloBreak.apk
```

`dist/` is build output and is not tracked; `site/public/PeloBreak.apk` is the
only APK in version control, and the GitHub release uploads that same file.

### Targets for a YouTube class

A YouTube class has no resistance or cadence data, so the bike shows nothing to
follow. Kaleigh Cohen puts the target on the screen at each callout: a white box
in the top right corner with a big teal number and the word "RESISTANCE" under
it. `scripts/splash-targets.py` reads that box, so the target comes from her own
screen and not from what she says:

```sh
python -m pip install yt-dlp imageio-ffmpeg rapidocr-onnxruntime   # once
python scripts/splash-targets.py "https://www.youtube.com/watch?v=…" --show
```

It prints one row per target change, with the second her box showed the number.
Check a few rows against the video. Then save the class into a pack:

```sh
python scripts/splash-targets.py <link> --id kaleigh-after-party-11 \
    --name "11 min The After-Party, Tabata HIIT Cardio" \
    --pack-file packs/kaleigh-short.json --pack-name "Kaleigh Cohen · Up to 25 min"
```

The numbers are matched by shape against `scripts/splash-digits.json`, which
holds one shape or more per digit. A box the script cannot read is saved as
`unknown-NN.png` and printed with its second; label it in a file with one line
per second (`78 5`) and run again with `--learn labels.txt`. The big full-screen
"10" cards and the thin ring round the timer are not targets and are ignored.

Her box sits in the top right corner of older rides and on a card in the top
left of the newest ones, so both corners are read.

A ride is only added to a pack when nearly every number on screen was read, so
more than one frame in five unread keeps it out. A class built on a guess is
worse than no class. To read a list of rides unattended:

```sh
python scripts/splash-targets.py --batch rides.txt \
    --pack-file packs/kaleigh-short.json --pack-name "Kaleigh Cohen · Up to 25 min"
```

Each line is a link or an id, and may add a class id and a category:
`l4kx-EgI6Hk|kaleigh-mental-reset-21|intervals`.

For a whole channel, `scripts/add-rides.py` runs that batch over and over. Each
pass rebuilds the list: the rides the probe could read, that are not in the pack,
and that no earlier pass tried. A pass that gains nothing and shows YouTube's
block message waits 30 minutes and tries the same rides again. Ids are made once
per ride, so a second pass cannot rename a class:

```sh
python scripts/add-rides.py --pace 45
```

It reads `probe-all.json` in the temp folder by default; `--probe`, `--list`,
`--tried` and `--log` put those files somewhere else. A ride is saved as soon as
it is read, and the version goes up once when the pass ends. A ride with no
title in the probe never gets an id: it is left out, and its video id goes to
the log.

Before a big run, find out which overlay each ride uses. The probe takes one
minute from the middle of a ride and says what it saw, so a ride that does not
work is found in under a minute instead of after a full read:

```sh
python scripts/splash-targets.py --probe rides.txt --probe-report probe.json --pace 20
```

Each line is `id|seconds|title`. `--pace` waits between rides, because YouTube
starts a bot check after a dozen quick downloads. A blocked ride is reported as
"failed", and a second run picks up where the first stopped.

Two more scripts keep a pack tidy after a big run. `scripts/tidy-kaleigh.py`
puts one true length at the front of each new name ("21 min 20-minute STRONG
BODY" becomes "21 min STRONG BODY") and rebuilds the id from that name. A class
whose name has no whole minutes is kept and printed, never dropped, and the
classes that were in the pack at the last commit are left alone:

```sh
python scripts/tidy-kaleigh.py
```

`scripts/check-pack.py` checks the pack before a release: each name starts with
the minutes its parts add up to, ids and videos appear once, every part but the
warm up has an effort from 5 to 9, the warm up comes first, and
`packs/index.json` agrees with the pack. It exits 1 when it finds a problem:

```sh
python scripts/check-pack.py
```

When the instructor does not show the target, `scripts/youtube-callouts.py` reads
the captions instead and builds the targets from the callouts ("find seven", "in
the 80s", "add one up to an eight"):

```sh
python scripts/youtube-callouts.py "https://www.youtube.com/watch?v=…" --minutes 30
```

It prints a review grid of time, gear, cadence and the words it used. Read every
row before you keep it: dips, drills and music fool the parser, and a countdown
"5 4 3 2 1" can come out as a gear. Add
`--name "30 min …" --write ride/src/main/assets/workouts/pb-….json` to save the
class; the file name must equal the class id, and the name's first two words must
be "<minutes> min".

A class that speaks in gears up to ten is saved as `"effort": 8`, not as a knob
number, so the bike shows the rider's own numbers for that effort. Those come
from **5 min Find Your Effort Numbers**, which the rider runs and re-runs: it
walks effort 2 to 10 and the rider presses Save at each step. Use `--resistance`
if you want knob numbers in the file instead.

The signing key is not in the repository on purpose: with it, anyone could sign
an APK that Android accepts as an update to an installed PeloBreak. See
`keystore/README.txt`.

## How it works

`kadb` speaks ADB over TCP directly from the app; no external binaries. Discovery
combines mDNS (`_adb-tls-connect`, `_adb-tls-pairing`) with a bounded sweep for
port 5555. Everything the app changes is recorded in `SharedPreferences` so
Restore has a list to reverse.

Android 11 and later wraps its wireless-debugging port in TLS, and it forgets a
debugging authorisation after a week without a connection
(`adb_allowed_connection_time`). A bike that worked last month therefore answers
with a certificate alert. PeloBreak keeps its mDNS listener running while the
Connect screen is open, so a refusal does not dead-end: it starts watching for the
pairing service at that moment, fills the pairing address in by itself as soon as
the dialog opens on the bike, and asks only for the six digits. Once paired it
reconnects on whichever port the bike advertises, because wireless debugging picks
a new one each time it is switched on.

Before any of that, every attempt tries the plain network-debugging port. It is
the only route that never wants a code — Android just shows its "Allow debugging?"
box on the bike — so a bike that still answers on 5555 gets back in with one tap
even when its encrypted port has forgotten this phone.

Once a session works, PeloBreak asks the bike to keep that port: `setprop
persist.adb.tcp.port 5555`, then read back with `getprop`, because a refused
`setprop` can still exit quietly. The Connect screen reports the read-back —
accepted, or the bike's own refusal — instead of assuming it worked. A bike that
takes it answers on 5555 after every reboot, so the code and the cable stay away.
**Undo everything** clears the property again — last, because clearing the running
`service.adb.tcp.port` restarts adbd and drops the connection — and reads it back
first, so the result page says what the bike actually kept.

For the cable step, kadb's USB transport is internal, so `data/usb/` carries a
small standalone client: the 24-byte ADB header, CNXN, AUTH (RSA PKCS#1 v1.5 over
the bike's token, signed with kadb's own key from `KadbCert`), and a single
`OPEN tcpip:5555`. It opens nothing else over the cable — no shell, no push, no
install — and treats the link dropping after `OKAY` as success, because adbd
restarts when it switches to TCP mode.

## Credits

Built on the work of [OpenPelo](https://github.com/doudar/Openpelo),
[OpenRide](https://github.com/digitalducktape/OpenRide),
[Grupetto](https://github.com/doudar/grupetto) and the apps it installs. Those
projects did the reverse engineering; PeloBreak is the phone-only delivery route.

PeloBreak Ride, the app for the bike's own screen, is a fork of
[Pelojack](https://gitlab.com/jackwallner/pelojack), Jack Wallner's MIT-licensed
Bike+ app, taken at a pinned commit: the classes, the workout engine, the ride
screen, the summary, the history and the bike connection are his, with his notice
kept in `ride/NOTICE`. The fork drops the two parts that belong to his own household's
tablet — the RuneScape/Nanit overlay and the camera — and does not claim the home
screen, which is PeloBreak Home's job; auto-follow and ERG default off, because the
original Bike's resistance is a knob you turn rather than a motor the app can drive.
The music bar, the Apple Watch link and the devlink update path stay. PeloBreak adds
its own classes, the script that keeps them in step with his as he writes more, and a
catalogue entry so the bike's home screen updates the app from this project's GitHub
releases.
