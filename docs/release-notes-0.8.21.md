# PeloBreak 0.8.21

## The ride screen tells the truth about resistance

The ride screen showed –, +, –5 and +5 around the resistance number. On the original Bike the
knob is the only control, so those buttons did nothing, and the app only said so on the Bike
screen, out of sight during a ride.

Now the app asks the bike whether it has a resistance motor:

- **No motor (the original Bike):** the buttons and the Auto switch are gone. The tile shows
  the knob's position and adds "turn the knob" after the target, so the number is never
  mistaken for something the app set.
- **Motor (the Bike+ and the simulated bike):** the buttons and Auto stay, exactly as before.

`ride/src/main/assets/UPSTREAM.md` records the change: `hasResistanceMotor` in
`bike/Bike.kt`, false in `AffernetBike`, true in `BikePlus` and `SimulatedBike`.

## Files

- `PeloBreak-0.8.21-signed.apk` — the phone app (`app.pelobreak`), versionCode 53.
- `PeloBreak-Ride-0.8.21.apk` — the bike app (`app.pelobreak.ride`), versionCode 821, also
  inside the phone APK.

Same signing key as 0.8.19 and 0.8.20, so it installs over either.
