# PeloBreak 0.8.35

The phone app, with PeloBreak Home 1.4 and PeloBreak Ride 0.8.31 inside it.

## PeloBreak Home would not install

The bike answered:

```
INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package app.pelobreak.home signatures do not match
```

PeloBreak changed its signing key on 8 December. The Home on the bike was installed
before that, so Android sees a different author and refuses to update it. Android
will not update across keys; the old copy has to be removed first.

The phone now does that: when Android refuses a send for that reason, it removes the
old copy and installs the new one straight away. The bike's screen can be empty for
a few seconds while this happens.

## The card kept the old version

After a send, the phone kept the version it read when it connected. So the class app
card still said "The bike has 0.8.26" after 0.8.31 had been installed, and there was
no way to tell whether the send had worked.

The phone now reads the bike's versions again after every send, and the message says
which version went across.

## To get the bike up to date

1. Update the phone to 0.8.35.
2. On the phone, open Apps and press **Update PeloBreak Home**. The old copy is
   removed and the new one installed.
3. On the bike, press Home. The card for PeloBreak Ride 0.8.31 appears.
4. Press Install on the bike and confirm.
