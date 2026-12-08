PeloBreak sideload key
======================

File:      pelobreak-sideload.jks
Alias:     pelobreak
Passphrase: keystore/.pass, one line, gitignored, on this machine only.
           scripts/release.sh reads it when PELOBREAK_KEYSTORE_PASS is not set.

Key: 4096-bit RSA, self-signed, valid 10,000 days, generated 2026-12-08.
Certificate SHA-256 (the value the catalogue pins for app.pelobreak.ride):
  4e340e9e78e0be1226cd242c0806c76621f5cc1d005640133a48603ae55627ed

ROTATION, 2026-12-08
--------------------
The key used up to 0.8.18 could no longer be unlocked: its passphrase had been removed
from the repository and was not kept anywhere else. It is preserved, locked, as
keystore/pelobreak-sideload-0.8.18.jks in case the passphrase ever turns up.

Every copy installed before 0.8.19 is signed with that old key, so Android will refuse
0.8.19 as an update. Those bikes must uninstall PeloBreak, PeloBreak Home and PeloBreak
Ride first, then install fresh. From 0.8.19 on, this key is the one to keep.

This is a self-signed identity used only to sign sideloadable PeloBreak builds. With this
file, anyone could sign an APK that Android accepts as an update to an installed PeloBreak,
so it stays out of version control and the passphrase lives beside it, not inside the repo.
Back both up somewhere private (password manager, encrypted volume).

It is not a distribution key. If PeloBreak ever ships through a store or a self-update
channel, generate a separate release key, keep it off the repository, and rotate deliberately
with an announced reinstall.

Build with:
  scripts/release.sh
or by hand:
  zipalign -f -p 4 app-release-unsigned.apk aligned.apk
  apksigner sign --ks keystore/pelobreak-sideload.jks --ks-key-alias pelobreak \
    --ks-pass env:PELOBREAK_KEYSTORE_PASS --key-pass env:PELOBREAK_KEYSTORE_PASS \
    --out PeloBreak.apk aligned.apk
