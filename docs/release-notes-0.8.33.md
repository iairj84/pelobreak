# PeloBreak 0.8.33

The phone app, with PeloBreak Home 1.4 and PeloBreak Ride 0.8.31 inside it.

## Why the bike stopped offering updates

PeloBreak publishes two kinds of release: the phone app, and the bike app. Each
release carries one file. Both the phone and the bike asked GitHub for the **newest
release** and looked for their own file in it.

So the two hid each other. When a phone release was newest, the bike found no bike
file and offered nothing. When a bike release was newest, the phone found no phone
file and offered nothing. The bike has been on PeloBreak Ride 0.8.26 since the last
phone release.

Both now read the release list and take the newest release that carries their own
file.

## PeloBreak Home 1.4

Home learned about PeloBreak Ride on 8 December, but its version number did not
change, so the bike could not tell the new Home from the old one. Home is now 1.4,
and it looks for updates as soon as it has been updated itself.

A failed check is now written to the log, so a bike that cannot reach GitHub no
longer looks the same as a bike that is up to date.

## Sending Home again

The phone's Apps screen used to disable the Home button once the bike started on
PeloBreak Home, so a newer Home could not be sent. The button now says **Send it
again** and sends the copy inside this build.

## To get the bike up to date

1. Update the phone to 0.8.33.
2. On the phone, open Apps and press **Send it again** under the bike's home screen.
3. On the bike, press Home. The card for PeloBreak Ride 0.8.31 appears.
4. Press Install on the bike and confirm.
