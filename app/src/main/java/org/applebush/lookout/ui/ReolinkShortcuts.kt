package org.applebush.lookout.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SolarPower
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.applebush.lookout.data.Repo

private const val REOLINK_PACKAGE = "com.mcu.reolink"

/** Opens the Reolink app (it has no link to a specific camera), or its Play Store page if missing. */
fun openReolinkApp(ctx: Context) {
    val launch = ctx.packageManager.getLaunchIntentForPackage(REOLINK_PACKAGE)
    if (launch != null) {
        ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return
    }
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$REOLINK_PACKAGE")))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(ctx, "Reolink app not installed", Toast.LENGTH_SHORT).show()
    }
}

/** A Cameras-screen tile for a solar/battery camera that lives in the Reolink app. */
@Composable
fun ReolinkTile(name: String, compact: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Box(
        modifier.clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable { openReolinkApp(ctx) }
            .fillMaxWidth()
            .aspectRatio(if (compact) 16f / 9f else 16f / 6f),
    ) {
        Icon(
            Icons.Outlined.SolarPower, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.Center).size(if (compact) 32.dp else 40.dp),
        )
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    name,
                    style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                )
                Text("Opens in Reolink", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open Reolink", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun ReolinkShortcutSettings(repo: Repo) {
    val scope = rememberCoroutineScope()
    val names by repo.reolinkShortcuts.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }

    SectionHeader("Reolink app shortcuts")
    Text(
        "Solar/battery cameras that can't stream to Frigate. They appear on the Cameras screen and open the Reolink app.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    names.forEach { n ->
        ListItem(
            headlineContent = { Text(n) },
            trailingContent = {
                IconButton(onClick = { scope.launch { repo.saveReolinkShortcuts(names - n) } }) {
                    Icon(Icons.Outlined.Close, "Remove")
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(newName, { newName = it }, label = { Text("Camera name") }, singleLine = true, modifier = Modifier.weight(1f))
        TextButton(
            enabled = newName.isNotBlank(),
            onClick = {
                val n = newName.trim()
                scope.launch { if (n !in names) repo.saveReolinkShortcuts(names + n) }
                newName = ""
            },
        ) { Text("Add") }
    }
    Spacer(Modifier.width(1.dp))
}
