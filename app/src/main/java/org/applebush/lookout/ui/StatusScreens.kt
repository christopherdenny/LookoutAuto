package org.applebush.lookout.ui

import androidx.annotation.OptIn as AndroidXOptIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.applebush.lookout.auto.CAR_APP
import org.applebush.lookout.auto.CarTailscaleSettings
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName

// ---- Status -------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(repo: Repo, baseUrl: String, onSettings: () -> Unit) {
    val stats = rememberLoader("status") { repo.stats() }
    LaunchedEffect(stats) { while (true) { delay(15_000); stats.refresh() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Status", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = stats::refresh) { Icon(Icons.Outlined.Refresh, "Refresh") }
                    IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
                },
            )
        },
    ) { pad ->
        val s = stats.data
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            if (s == null) { item { LoadingOrError(stats) }; return@LazyColumn }
            item {
                SectionHeader("Server")
                Panel {
                    KeyValue("Address", baseUrl)
                    KeyValue("Frigate version", s.service.version)
                    s.service.latestVersion?.let { KeyValue("Latest version", it) }
                    KeyValue("Uptime", formatUptime(s.service.uptime))
                }
                SectionHeader("Detectors")
                Panel { s.detectors.forEach { (n, d) -> KeyValue(n, "%.1f ms".format(d.inferenceSpeed)) } }
                SectionHeader("Cameras")
                Panel {
                    s.cameras.forEach { (name, c) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (c.online) Icons.Filled.CheckCircle else Icons.Filled.Error, null,
                                tint = if (c.online) GoodGreen else AlertRed, modifier = Modifier.size(28.dp),
                            )
                            Spacer(Modifier.width(16.dp))
                            Column {
                                Text(name.prettyName(), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "%.1f fps · Detection %.1f fps · Connection: %s".format(c.cameraFps, c.detectionFps, c.connection),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.size(24.dp))
            }
        }
    }
}

@Composable
internal fun Panel(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) { Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { content() } }
}

// ---- Settings -----------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(repo: Repo, baseUrl: String, authenticated: Boolean, onBack: () -> Unit, onAlerts: () -> Unit) {
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            SectionHeader("Connection")
            Panel {
                KeyValue("Server", baseUrl)
                KeyValue("Mode", if (authenticated) "Signed in (JWT)" else "Unauthenticated")
                KeyValue("Certificate pin", if (repo.session.certPinSha256.isNullOrBlank()) "None" else "Pinned")
                KeyValue("Cloudflare Access", if (repo.session.cfClientId.isNullOrBlank()) "Off" else "Service token")
            }
            if (!authenticated) {
                Banner(
                    title = "Unauthenticated connection",
                    body = "Port 5000 has no login. Keep it LAN-only and switch to 8971 when you can.",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                )
            }
            if (CAR_APP) CarTailscaleSettings(onRemoved = { repo.signOut() })
            LiveVideoSettings(repo)
            LinkedCamerasSettings(repo)
            ViewOnlyCamerasSettings(repo)
            if (!CAR_APP) {
                ReolinkShortcutSettings(repo)
                SectionHeader("Notifications")
                Button(onClick = onAlerts, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Alert rules") }
            }
            Spacer(Modifier.size(16.dp))
            Button(onClick = { scope.launch { repo.signOut() } }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(if (authenticated) "Sign out" else "Change server")
            }
        }
    }
}
