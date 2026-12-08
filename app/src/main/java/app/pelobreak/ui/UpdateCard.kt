package app.pelobreak.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.pelobreak.data.UpdateUi
import java.util.Locale

/**
 * The whole update flow lives in one card: it appears only when GitHub has a newer
 * tag, downloads on the first tap, and hands the file to Android's installer on the
 * second. Nothing here touches the bike.
 */
@Composable
fun UpdateCard(vm: PeloBreakViewModel) {
    val update = vm.ui.update
    if (!update.available && update.message == null && update.error == null) return

    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.canInstallPackages()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = context.canInstallPackages()
    }

    Panel(
        borderColor = if (update.ready) Moss.copy(alpha = 0.6f) else Orange.copy(alpha = 0.5f),
        background = if (update.ready) Color(0xFFEDF2E9) else Color(0xFFFBF1DF)
    ) {
        SectionLabel(
            if (update.ready) "Ready to install" else "New build",
            if (update.ready) Moss else Orange
        )
        Spacer(Modifier.height(5.dp))
        Text(
            headline(update),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
        )
        Spacer(Modifier.height(3.dp))
        Text(body(update), style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                update.ready -> PrimaryButton(
                    text = if (allowed) "Install" else "Allow installs",
                    onClick = {
                        if (!allowed) {
                            context.openInstallSettings()
                        } else {
                            vm.installUpdate()
                        }
                    }
                )

                update.available -> PrimaryButton(
                    text = "Update",
                    onClick = { vm.downloadUpdate() },
                    enabled = !update.downloading,
                    busy = update.downloading
                )

                else -> TextButton(onClick = { vm.dismissUpdateMessage() }) {
                    Text("OK", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    }
}

private fun headline(update: UpdateUi): String = when {
    update.ready -> "PeloBreak ${update.versionName} is ready"
    update.versionName != null -> "PeloBreak ${update.versionName} is out"
    else -> "PeloBreak"
}

private fun body(update: UpdateUi): String = when {
    update.error != null -> update.error
    update.message != null -> update.message
    update.downloading -> {
        val percent = (update.progress * 100).toInt().coerceIn(0, 100)
        val size = if (update.sizeBytes > 0) " of ${megabytes(update.sizeBytes)}" else ""
        "Downloading… $percent%$size"
    }
    update.ready -> "Android's installer takes it from here. Updating the app does not touch your bike or its settings."
    else -> buildString {
        append("The newer build is on GitHub")
        if (update.sizeBytes > 0) append(" (${megabytes(update.sizeBytes)})")
        append(". It replaces this copy in place — your bike is left alone.")
    }
}

private fun megabytes(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)

private fun Context.canInstallPackages(): Boolean =
    packageManager.canRequestPackageInstalls()

private fun Context.openInstallSettings() {
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        .setData(Uri.parse("package:$packageName"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}
