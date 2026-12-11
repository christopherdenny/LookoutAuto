package org.applebush.lookout.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName

/** Settings for real-time video from Frigate's go2rtc RTSP restream. */
@Composable
fun LiveVideoSettings(repo: Repo) {
    val scope = rememberCoroutineScope()
    val live by repo.live.collectAsStateWithLifecycle()
    var port by remember(live) { mutableStateOf(live.port.toString()) }
    var user by remember(live) { mutableStateOf(live.user) }
    var pass by remember(live) { mutableStateOf(live.pass) }
    var reoPort by remember(live) { mutableStateOf(live.reoPort.toString()) }
    var reoPass by remember(live) { mutableStateOf(live.reoPass) }
    var saved by remember { mutableStateOf(false) }

    SectionHeader("Live video")
    ListItem(
        headlineContent = { Text("Live video on Wi-Fi") },
        supportingContent = { Text("Smooth real-time video in fullscreen. Falls back to snapshots on mobile data or if the stream fails.") },
        trailingContent = {
            Switch(live.enabled, { on -> scope.launch { repo.saveLive(live.copy(enabled = on)) } })
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
    if (live.enabled) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(
                port, { port = it.filter(Char::isDigit).take(5); saved = false },
                label = { Text("RTSP port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                user, { user = it; saved = false }, label = { Text("RTSP username (if set in go2rtc)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                pass, { pass = it; saved = false }, label = { Text("RTSP password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Battery cameras (reostream)",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 16.dp),
            )
            OutlinedTextField(
                reoPort, { reoPort = it.filter(Char::isDigit).take(5); saved = false },
                label = { Text("reostream control page port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                reoPass, { reoPass = it; saved = false }, label = { Text("reostream control page password") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Lookout signs in to reostream to wake a battery camera when you open it. Leave blank to use go2rtc only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = {
                    scope.launch {
                        repo.saveLive(live.copy(
                            port = port.toIntOrNull() ?: 8554, user = user.trim(), pass = pass,
                            reoPort = reoPort.toIntOrNull() ?: 8562, reoPass = reoPass,
                        ))
                        saved = true
                    }
                },
                modifier = Modifier.padding(top = 8.dp),
            ) { Text(if (saved) "Saved" else "Save live video settings") }
            Text(
                "Streams come from Frigate's go2rtc restream on port 8554, named after each camera.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

/**
 * Which cameras can see the same moving object, used to group sightings into one incident.
 * Starts as "everything linked"; the first change turns it into an explicit, two-way list.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun LinkedCamerasSettings(repo: Repo) {
    val scope = rememberCoroutineScope()
    val links by repo.neighbors.collectAsStateWithLifecycle()
    val cams = rememberLoader("link-cams") { repo.stats().cameras.keys.sorted() }
    var open by remember { mutableStateOf<String?>(null) }

    SectionHeader("Linked cameras")
    Text(
        "Cameras that can see the same area, so one person walking past several of them shows up as a single incident. " +
            if (links.isEmpty()) "Right now every camera is linked to every other." else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    val all = cams.data ?: return
    fun linkedTo(a: String) = if (links.isEmpty()) (all - a).toSet() else links[a].orEmpty()

    all.forEach { cam ->
        val mine = linkedTo(cam)
        ListItem(
            headlineContent = { Text(cam.prettyName()) },
            supportingContent = {
                Text(if (mine.isEmpty()) "Not linked" else mine.sorted().joinToString { it.prettyName() })
            },
            modifier = Modifier.clickable { open = if (open == cam) null else cam },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        if (open == cam) {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                (all - cam).forEach { other ->
                    val on = other in mine
                    FilterChip(on, {
                        scope.launch {
                            // Materialize the "all linked" default, then flip this pair both ways.
                            val base = if (links.isEmpty()) all.associateWith { (all - it).toSet() } else links
                            val m = base.toMutableMap()
                            m[cam] = if (on) m[cam].orEmpty() - other else m[cam].orEmpty() + other
                            m[other] = if (on) m[other].orEmpty() - cam else m[other].orEmpty() + cam
                            repo.saveNeighbors(m)
                        }
                    }, label = { Text(other.prettyName()) })
                }
            }
        }
    }
    if (links.isNotEmpty()) {
        androidx.compose.material3.TextButton(
            onClick = { scope.launch { repo.saveNeighbors(emptyMap()) } },
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Reset: link all cameras") }
    }
}

/** Restream-only cameras (go2rtc streams that aren't Frigate cameras): pick which show on the Cameras screen. */
@Composable
fun ViewOnlyCamerasSettings(repo: Repo) {
    val scope = rememberCoroutineScope()
    val hidden by repo.hiddenViewOnly.collectAsStateWithLifecycle()
    val all = rememberLoader("vo-all") { repo.allRestreams(repo.stats().cameras.keys) }
    val list = all.data ?: return
    if (list.isEmpty()) return
    SectionHeader("View-only cameras")
    Text(
        "Streams in Frigate's go2rtc section that aren't Frigate cameras. They show live video only: no alerts, reviews or recordings.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    val powered by repo.poweredViewOnly.collectAsStateWithLifecycle()
    list.forEach { name ->
        val isPowered = name in powered
        ListItem(
            headlineContent = { Text(name.prettyName()) },
            supportingContent = {
                FilterChip(
                    !isPowered,
                    { scope.launch { repo.setViewOnlyPowered(name, !isPowered) } },
                    label = { Text(if (isPowered) "Always powered" else "Battery: connects on tap only") },
                )
            },
            trailingContent = {
                Switch(name !in hidden, { show -> scope.launch { repo.setViewOnlyHidden(name, !show) } })
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}
