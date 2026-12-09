# PeloBreak 0.8.32

The phone app, with PeloBreak Home 1.4 and PeloBreak Ride 0.8.31 inside it.

## The bike now offers PeloBreak Ride updates

PeloBreak Home is the bike's home screen. It checks the apps on the bike and offers
a newer build as a card. It learned about PeloBreak Ride on 8 December, but its
version number did not change, so the bike could not tell the new Home from the old
one and never offered a ride update.

Home is now **1.4**, and the bike will take it. After that, the card for PeloBreak
Ride appears on the bike's home screen.

Home also looks for updates as soon as it has been updated itself, instead of
waiting for its twelve-hour timer.

## Sending Home again

The phone's Apps screen used to disable the Home button once the bike started on
PeloBreak Home, so a newer Home could not be sent. The button now says **Send it
again** and sends the copy inside this build.

## The phone finds its own updates again

The phone asked GitHub for the newest release and looked for its own file in it.
Since 0.8.28 the releases have been the bike app alone, so there was no phone file
and the phone offered nothing. It now reads the release list and takes the newest
release that carries a phone build.

## To get the bike up to date

1. Update the phone to 0.8.32.
2. On the phone, open Apps and press **Send it again** under the bike's home screen.
3. On the bike, press Home. The card for PeloBreak Ride 0.8.31 appears.
4. Press Install on the bike and confirm.
