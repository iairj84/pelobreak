package app.pelobreak.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pelobreak.data.CatalogApp
import app.pelobreak.data.alreadyHasVersion
import app.pelobreak.data.HomeApp
import app.pelobreak.data.RideApp
import app.pelobreak.data.ResolvedApp
import app.pelobreak.data.STREAMING_APPS
import app.pelobreak.data.STREAMING_PLUGIN
import app.pelobreak.data.Screen
import app.pelobreak.data.UiState

/**
 * Choosing apps is the one decision PeloBreak asks for, so this screen holds nothing
 * else: no versions, no sizes, no Android numbers, no switches. The button installs the
 * ticked apps and then does the rest of the setup by itself.
 */
@Composable
fun AppsScreen(vm: PeloBreakViewModel) {
    val ui = vm.ui
    val sdk = ui.bikeInfo?.sdk ?: 0
    // The oldest Android anything in the catalogue asks for: below it, nothing fits.
    val floor = ui.catalog.minOfOrNull { it.app.minSdk } ?: 26
    val android = ui.bikeInfo?.androidVersion?.takeIf { it.isNotBlank() } ?: "an older version"
    // A .apk from this phone goes over as it is: no version to compare and no promise
    // the bike can run it. Android's own picker means any file the phone can hand over.
    val pickApk = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.sendOwnApk(uri)
    }
    val chosen = ui.catalog.count { resolved ->
        resolved.app.id in ui.selected && fits(resolved.app, sdk)
    }

    ManualScaffold(
        step = Screen.APPS,
        title = "Pick your",
        accent = "apps.",
        subtitle = "Tick what you want on the bike. An app marked “Update ready” is newer than the copy there, and starts ticked — so the button updates it.",
        connected = ui.connected,
        status = statusText(ui),
        onBack = vm::back,
        nextLabel = when {
            chosen == 0 -> "Tick one first"
            chosen == 1 -> "Set up with 1 app"
            else -> "Set up with $chosen apps"
        },
        nextEnabled = chosen > 0 && !ui.catalogLoading,
        busy = false,
        onNext = vm::installChosen
    ) {
        if (ui.catalogLoading) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 1.5.dp,
                    color = Orange
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "Checking the newest versions…",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        if (ui.catalogError != null) {
            MessageBanner(ui.catalogError, true)
            TextButton(onClick = vm::loadCatalog) {
                Text(
                    "TRY AGAIN",
                    style = MaterialTheme.typography.labelSmall,
                    color = Orange
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        if (sdk in 1 until floor) {
            // Older than everything in the catalogue, so nothing below can be ticked. Said
            // here rather than at the end of a setup that installs nothing.
            Spacer(Modifier.height(4.dp))
            Text(
                "This bike runs Android $android, and every app PeloBreak installs needs a " +
                    "newer one — so none of them can go on this bike, and nothing on it has been " +
                    "changed.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(10.dp))
        } else if (sdk in 1..28) {
            Spacer(Modifier.height(4.dp))
            Text(
                "This bike is a little old for OpenRide. Grupetto still works, and the rest are here if you want them.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(10.dp))
        }

        Spacer(Modifier.height(14.dp))
        // The bike's own home screen, first because it is the one PeloBreak can hand over
        // without help. The automatic setup only sends it to a bike with nowhere to start,
        // so a bike that already has a home screen needs this button.
        val homeInstalled = HomeApp.ids.any { id -> ui.bikeInfo?.has(id) == true }
        val homeIsHome = ui.bikeInfo?.homePackage == HomeApp.PACKAGE
        // What the bike holds against what this phone carries, so an old copy is visible.
        val homeHeld = ui.bikeVersions[HomeApp.PACKAGE]
        val homeCarried = ui.bundledVersions[HomeApp.PACKAGE]
        val homeNeedsUpdate = homeHeld != null && homeCarried != null && !alreadyHasVersion(homeHeld, homeCarried)
        val legacyIsHome = ui.bikeInfo?.homePackage == HomeApp.LEGACY_PACKAGE
        // Whether the bike already starts on a launcher of its own. The sentence below says
        // which of the two setups this bike is on instead of assuming one of them.
        val bikeHasHome = ui.bikeInfo?.hasOtherHome == true
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("The bike's home screen")
                Spacer(Modifier.width(8.dp))
                if (homeIsHome) {
                    Pill("Home screen", Orange)
                } else {
                    Pill("Recommended", Orange)
                    if (homeInstalled) {
                        Spacer(Modifier.width(5.dp))
                        Pill("On bike", Moss)
                    }
                }
                if (homeNeedsUpdate) {
                    Spacer(Modifier.width(5.dp))
                    Pill("Update ready", Orange)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "PeloBreak Home is one page for the bike: the time, and a tile for every app " +
                    "on it. Nothing to swipe for, and its own background, so the bike never " +
                    "shows an empty black screen. " +
                    if (bikeHasHome) {
                        "Your bike already starts on a home screen of its own, so PeloBreak " +
                            "does not change it by itself. The button does both things: it " +
                            "installs PeloBreak Home on the bike, then makes it the screen the " +
                            "bike starts on. Undo puts the bike's own home screen back."
                    } else {
                        "This bike has no other home screen to start on, so the normal setup " +
                            "installs PeloBreak Home by itself. The button does the same now: it " +
                            "installs PeloBreak Home on the bike, then makes it the screen the " +
                            "bike starts on. Undo puts the bike's own home screen back."
                    },
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(10.dp))
            // A bike that already starts on PeloBreak Home still needs a way to take a
            // newer copy of it, so the button stays live and sends the copy in this build.
            if (homeNeedsUpdate) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "The bike has $homeHeld. This phone carries $homeCarried.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = when {
                    ui.homeBusy -> "Sending…"
                    homeNeedsUpdate -> "Update PeloBreak Home"
                    homeIsHome -> "Send it again"
                    legacyIsHome -> "Replace the old home screen"
                    homeInstalled -> "Make it the bike's Home"
                    else -> "Install PeloBreak Home as Home"
                },
                onClick = vm::sendHomeApp,
                enabled = !ui.homeBusy && ui.bikeInfo != null,
                modifier = Modifier.fillMaxWidth()
            )
            if (ui.homeSendMessage != null) {
                Spacer(Modifier.height(10.dp))
                MessageBanner(ui.homeSendMessage, false)
            }
        }

        Spacer(Modifier.height(14.dp))

        // The class app: it lives on the bike's own screen, so it is sent rather than
        // offered for the phone, and it never changes what the bike starts into.
        val rideInstalled = ui.bikeInfo?.has(RideApp.PACKAGE) == true
        val rideHeld = ui.bikeVersions[RideApp.PACKAGE]
        val rideCarried = ui.bundledVersions[RideApp.PACKAGE]
        val rideNeedsUpdate = rideHeld != null && rideCarried != null && !alreadyHasVersion(rideHeld, rideCarried)
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("The class app")
                Spacer(Modifier.width(8.dp))
                Pill(
                    when {
                        rideNeedsUpdate -> "Update ready"
                        rideInstalled -> "On bike"
                        else -> "Recommended"
                    },
                    if (rideInstalled && !rideNeedsUpdate) Moss else Orange
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "PeloBreak Ride is the class app for the bike's own screen: Jack Wallner's " +
                    "classes with the targets as numbers to turn to, live cadence, resistance, " +
                    "power and heart rate, the music bar, and your ride history. It needs the " +
                    "bike, so it is not installed on the phone.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (rideNeedsUpdate) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "The bike has $rideHeld. This phone carries $rideCarried.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = when {
                    ui.rideBusy -> "Sending…"
                    rideNeedsUpdate -> "Update PeloBreak Ride"
                    rideInstalled -> "Send it again"
                    else -> "Send PeloBreak Ride to the bike"
                },
                onClick = vm::sendRideApp,
                enabled = !ui.rideBusy && ui.bikeInfo != null,
                modifier = Modifier.fillMaxWidth()
            )
            if (ui.rideSendMessage != null) {
                Spacer(Modifier.height(10.dp))
                MessageBanner(ui.rideSendMessage, false)
            }
        }

        Spacer(Modifier.height(14.dp))

        ui.catalog.forEach { resolved ->
            val app = resolved.app
            val compatible = fits(app, sdk)
            val packageId = app.packageId ?: ""
            val held = ui.bikeVersions[packageId]
            AppCard(
                resolved = resolved,
                checked = app.id in ui.selected,
                compatible = compatible,
                installed = ui.bikeInfo?.has(packageId) == true,
                update = held != null && !alreadyHasVersion(held, resolved.version),
                onToggle = { vm.toggleApp(app.id) }
            )
            Spacer(Modifier.height(8.dp))
        }

        if (ui.catalog.isEmpty() && !ui.catalogLoading && ui.catalogError == null) {
            Panel {
                Text(
                    "No apps to show yet. Go back and connect to the bike.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Line)
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (chosen == 1) "1 app" else "$chosen apps",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp)
                )
                Text(
                    "Added to whatever is already on the bike",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Pill("Wi-Fi", Moss)
        }

        Spacer(Modifier.height(6.dp))
        TextButton(onClick = { vm.go(Screen.DONE) }, modifier = Modifier.fillMaxWidth()) {
            Text(
                "SKIP FOR NOW",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = Ink,
                    fontWeight = FontWeight.Bold
                )
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            "PeloBreak downloads each app and puts it on the bike for you, then pauses Peloton's update services so a firmware update cannot undo it.",
            style = MaterialTheme.typography.bodySmall
        )

        // A streaming app on the bike is what makes this worth offering, and the panel stays
        // after the tap: it is the only place that says the plugin is now off.
        val pluginOn = ui.bikeInfo?.isOn(STREAMING_PLUGIN.packageId) == true
        val streamingHere = STREAMING_APPS.any { id -> ui.bikeInfo?.has(id) == true }
        if (streamingHere) {
            Spacer(Modifier.height(16.dp))
            Panel {
                SectionLabel("Netflix and Prime", Orange)
                Spacer(Modifier.height(5.dp))
                Text(
                    if (pluginOn) {
                        "Peloton's plugin closes these apps on a bike that is not signed in, " +
                            "and switching it off is the fix. On a Tread the speed and incline bar " +
                            "and the Tread Lock indicator go with it, so it is a choice and not " +
                            "part of setup. Undo everything puts it back."
                    } else {
                        "Peloton's plugin is off, so these apps can open. Undo everything puts " +
                            "it back."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (pluginOn) {
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton(
                        text = if (ui.streamingBusy) "Turning it off…" else "Turn off Peloton's plugin",
                        onClick = vm::turnOffStreaming,
                        enabled = !ui.streamingBusy && ui.bikeInfo != null,
                        modifier = Modifier.fillMaxWidth()
                    )
                    // Only a failure needs saying here; the body already reports success.
                    if (ui.streamingMessage != null) {
                        Spacer(Modifier.height(10.dp))
                        MessageBanner(ui.streamingMessage, false)
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Panel {
            SectionLabel("Your own app")
            Spacer(Modifier.height(5.dp))
            Text(
                "Any .apk you have downloaded to this phone. It may not work: the bike can refuse the wrong processor, an Android newer than the bike runs, or a copy signed by someone else — and an app can install and still not run there. The transfer log always says what happened.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(10.dp))
            SecondaryButton(
                text = "Send an app from this phone",
                onClick = {
                    pickApk.launch(
                        arrayOf(
                            "application/vnd.android.package-archive",
                            "application/octet-stream"
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun fits(app: CatalogApp, sdk: Int): Boolean = sdk == 0 || sdk >= app.minSdk

@Composable
private fun AppCard(
    resolved: ResolvedApp,
    checked: Boolean,
    compatible: Boolean,
    installed: Boolean,
    update: Boolean,
    onToggle: () -> Unit
) {
    val app = resolved.app

    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, if (checked && compatible) Ink else Line, CardShape)
            .background(if (checked && compatible) Paper2 else Paper, CardShape)
            .clickable(enabled = compatible, onClick = onToggle)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
                    .border(1.dp, if (checked) Moss else LineDark)
                    .background(if (checked) Moss else Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                if (checked) {
                    Text("✓", color = Paper2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        app.name,
                        style = MaterialTheme.typography.titleLarge.copy(
                            color = if (compatible) Ink else Muted
                        )
                    )
                    Spacer(Modifier.width(7.dp))
                    if (app.core && compatible) Pill("Recommended", Orange)
                    if (installed) {
                        Spacer(Modifier.width(5.dp))
                        if (update) Pill("Update ready", Orange) else Pill("On bike", Moss)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    app.role.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = if (compatible) Orange else Muted,
                        fontStyle = FontStyle.Italic
                    )
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (compatible) app.description else "Not for this bike: it needs a newer Android than the bike has.",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = if (compatible) InkSoft else Muted
                    )
                )
            }
        }
    }
}
