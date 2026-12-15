# Improvements

Opportunities found by reading OpenPelo's issue tracker, Reddit, Grupetto's issues, the
TrainerRoad forum and the sideloading write-ups, then checked against PeloBreak's own code
so nothing here is already done. Order is the order worth taking them in, not a promise.

## Done

### A tile never reads as a class name — Home 1.5

DuckDuckGo's tile appeared as `com.duckduckgo.app.launch.Launcher` with the stock
Android icon right after the update card installed it, and was right again after a
refresh. While Android swaps a package in, its label and icon can come back unread,
so both names look like classes. The launcher now takes the name from the catalogue
when Android has none, and reads the tiles again when the card's install finishes.

### Undo takes the plain port back

The one lasting change a setup made was the one Undo left alone: `persist.adb.tcp.port`
survived a full restore, so a bike kept answering on 5555 after PeloBreak was gone.
Undo now clears it — last, because clearing the running `service.adb.tcp.port` restarts
adbd and drops the connection — and reads the property back before that, so a dropped
link cannot pass for a refusal. The Connect screen's “after a restart” panel has its own
button for a rider who wants the port off and everything else left alone.

### The bike updates its own apps — PeloBreak Home 1.1

The launcher checks on boot and at most every twelve hours, asks each app's maker for its
newest release, and offers a card above the tiles: *"Grupetto 0.0.65 is ready — Install"*.
Install downloads to the bike, checks the downloaded file's package name and signing
certificate against the catalogue's pin, and hands it to Android's installer; the rider taps
once to confirm. Phone side, PeloBreak grants the home screen `REQUEST_INSTALL_PACKAGES`
over adb when it sends the launcher, because the bike has no settings page for it.

The catalogue moved into a `:catalog` module compiled into both the phone app and the
launcher, so names, packages, repositories, file patterns and certificate pins are written
once.

### Updates reach the pinned apps too — Home 1.2

DuckDuckGo and Aurora Store were pinned to the build PeloBreak shipped with, and would never
have moved off it. F-Droid publishes every version it hosts, with the version code in the
file name, so both the phone's resolver and the launcher's card now read that metadata and
fetch the current build (`Fdroid.latest`, shared).

### The card proved itself on a bike — Home 1.3

Grupetto was downgraded to 0.0.63 on the test bike and the launcher's data cleared so the
twelve-hour gate could not skip the check. The card offered *"3 updates are ready — Grupetto
0.0.64 · Aurora Store 4.8.4 · DuckDuckGo 5.304.0"*; Android's own installer asked *"Do you
want to install an update to this existing application?"*; and after INSTALL the bike
reported `v0.0.64` with its overlay permission intact, Home still PeloBreak's, and nothing
in the crash buffer. The two F-Droid apps were on the list because they are genuinely behind
their pins, so both sources were exercised at once.

The test found three things, all fixed in 1.3:

- Android closes its install screen before it delivers the result, so the card sat on
  "Installing…" until Home was opened again. The installer's answer now refreshes the card.
- A restart inside the twelve-hour window forgot what the last check had found. The offers
  are kept with the timestamp, so the card comes back after a reboot without asking again.
- Grupetto 0.0.64 ships no label on its launcher activity, so its tile became
  `com.spop.poverlay.MainActivity`. The launcher now falls back to the app's own name.

### The sensor bridge is named as out of bounds

`com.onepeloton.affernetservice` is what carries cadence, resistance and power. PeloBreak
never switches it off, but nothing said so, and the Restore screen lists Peloton packages by
name. The health check now has a line for it ("On, and it stays on… PeloBreak never switches
this one off"), and the Undo description says the sensor bridge is never touched.

### An old bike is told the truth

The one-tap setup already filtered by `minSdk`, so it never force-installed OpenRide on a
bike that could not run it — the earlier note here was wrong. What it did do was dead-end
with "Choose at least one compatible app". Now a bike below the catalogue's floor is told on
the apps screen that nothing there can run on it, and the install path says the same and that
nothing on the bike was changed.

### A Peloton update is announced

Connecting compares the bike's build string with the one this phone saw last time, and when
it differs says so in the banner: *"on a new build (…) — run Check my bike before riding"*,
because that is when Peloton's app and update services can come back.

### Grupetto's Bluetooth name, said once

The result page explains that the bridge advertises as `PLTN-RB1VQ`, not "Grupetto", and that
the bike cannot pair with the bridge running on itself — pair from the phone, Zwift, a Garmin
or a Wahoo.

### Streaming, offered honestly

`com.onepeloton.systempluginui` is what closes Netflix and Prime on a bike that is not
signed in, and switching it off is the documented fix. The apps screen now offers to do it,
but only where a streaming app is actually installed and the plugin is still on, and says in
the same breath that a Tread loses its speed and incline bar and the Tread Lock indicator.
It is journalled like the updaters, so Undo everything puts it back.

Run end to end on the test bike: the panel appeared because Netflix is installed, the tap put
`com.onepeloton.systempluginui` in the bike's disabled list, and Netflix then opened and
stayed in front — where before it died in seconds and the bike bounced back to its home
screen. Undo everything enabled the plugin again, along with Peloton's app and its four
update services, and removed the apps PeloBreak had installed. Two things the run found are
fixed in 0.8.14: the panel used to vanish along with its own confirmation, and the result
page kept listing apps as installed after Undo had removed them, button and all.

### Undo hands the bike back, and removes only what is ticked

Undo used to switch Peloton's app and its updates back on *and* uninstall every catalogue app
it found on the bike — including a copy the rider already had, which contradicted its own
dialog. It now does the first half only: Peloton's packages come back on, the bike's home
screen goes back if PeloBreak changed it, and every app stays where it is. Anything leaving
the bike is a checkbox on the result page, none of them ticked, and the confirmation names
them again before it runs.

## Open

### Be the phone half

Pair the phone to Grupetto and record or export rides, with Switchback as a cheap catalogue
add. The only item here that is a new product rather than a fix: the bike's data currently
ends at the bike.

### Churned, once it has a build

Churned runs on the original Bike's head unit, follows the ride as a real HealthKit workout on
an Apple Watch — auto start, auto pause, auto end — and streams wrist heart rate back to the
bike's display, which a plain Grupetto broadcast does not do. It also re-broadcasts the bike as
a standard BLE Cycling Power sensor, so it is the Apple-shaped half of the same wish as "Be the
phone half", for a rider who watches rather than reads.

It cannot be a catalogue app yet: it is a personal project with no public APK, so there is
nothing to download and no publishing certificate to pin. An entry without a source would not
sit quietly either — `CatalogRepository.resolve` throws when it has neither a `pinnedUrl` nor a
`repo`, and `loadCatalog` resolves every app, so the apps screen would show that error in place
of the list. When a release exists it goes in with its `certSha256`, `repo` and `assetPattern`.
The watch half is watchOS and stays outside this app either way.

## Considered and rejected

- Telling the phone when the bike's launcher is old, so it can offer to send it again. Built,
  then removed: there is no installed base to rescue. Every release has 0–3 downloads (0.8.12
  has none), the repo has no stars, forks or watchers, and the only bike with PeloBreak on it
  runs the current launcher. The apps screen's existing send button already replaces it on
  demand, so the extra check on every connect and a banner nobody would see earned its removal.
  Worth revisiting only if PeloBreak is ever handed to someone else.
- Casting the bike's screen (latency and resolution make it worse than standing at it).
- Chasing DRM for the stock streaming apps instead of disabling the plugin that kills them.
- Per-rider launcher profiles (a bike in a home has one rider at a time).
- Installing updates silently, without the rider's tap.

## Known gaps

- The bike is proven: the update card installed Grupetto end to end, and the streaming
  toggle was run panel → tap → Netflix → Undo on it. The phone app's text has been read on a
  screen, though on the bike rather than on a phone.
- A Tread's speed and incline bar cannot be checked here — there is no Tread to lose it on.
- An F-Droid install now runs end to end, including the case that used to fail silently: an
  app removed on the bike after this phone connected is noticed and installed, rather than
  read off the stale package list as already there. Ticking an app on the result page removes
  exactly that app, named in the confirmation.
- Nothing new is proven on a bike. The port clearing and the signer check compile, and
  everything else here has been run end to end before, but 0.8.18 itself has not been
  through a setup. It is built, signed, tagged and released, and the site carries it.
- The launcher reaches a bike only when this phone sends it: setup, or the button on the apps
  screen.
