package org.applebush.lookout.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.applebush.lookout.alerts.AlertRules
import org.applebush.lookout.alerts.AlertService
import org.applebush.lookout.alerts.Notifier
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName

private val COMMON_LABELS = listOf("person", "car", "dog", "cat", "package", "bird")
private val COOLDOWNS = listOf(0 to "Off", 30 to "30 s", 60 to "1 min", 300 to "5 min", 900 to "15 min")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsScreen(repo: Repo, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rules by repo.rules.collectAsStateWithLifecycle()
    val status by AlertService.status.collectAsStateWithLifecycle()
    val cams = rememberLoader("alert-cams") { repo.stats().cameras.keys.sorted() }
    val seenLabels = rememberLoader("alert-labels") { repo.events().map { it.label }.distinct() }

    var notifAllowed by remember { mutableStateOf(Notifier.canPost(ctx)) }
    var batteryOk by remember { mutableStateOf(ignoresBatteryOptimizations(ctx)) }
    LifecycleResumeEffect(Unit) {
        notifAllowed = Notifier.canPost(ctx)
        batteryOk = ignoresBatteryOptimizations(ctx)
        onPauseOrDispose { }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifAllowed = it }

    fun save(r: AlertRules) { scope.launch { repo.saveRules(r) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alerts") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SwitchRow("Phone alerts", "Notify me when Frigate flags something", rules.enabled) { on ->
                    scope.launch {
                        if (on) {
                            repo.setLastAlertTs(System.currentTimeMillis() / 1000.0) // don't replay old activity
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifAllowed) {
                                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        repo.saveRules(rules.copy(enabled = on))
                        if (on) AlertService.start(ctx) else AlertService.stop(ctx)
                    }
                }
                if (rules.enabled) {
                    Text(
                        "Status: $status",
                        color = if (status.startsWith("Connected")) GoodGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                if (rules.enabled && !notifAllowed) {
                    Banner(
                        title = "Notifications are blocked",
                        body = "Android won't show Lookout's alerts until you allow notifications.",
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        onClick = { ctx.startActivity(appNotificationSettings(ctx)) },
                    )
                }
                if (rules.enabled && !batteryOk) {
                    Banner(
                        title = "Let Lookout run in the background",
                        body = "Tap to allow. On Samsung, also set Settings → Apps → Lookout → Battery → Unrestricted, " +
                            "or the phone may cut the connection when it sleeps.",
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        onClick = { requestIgnoreBattery(ctx) },
                    )
                }

                SectionHeader("What to notify")
                SwitchRow(
                    "Include detections",
                    "Frigate's config decides alert vs. detection (by default, people and cars are alerts)",
                    rules.includeDetections,
                ) { save(rules.copy(includeDetections = it)) }
                SwitchRow(
                    "Only unknown people",
                    "Skip person alerts when Frigate recognizes the face. Needs face recognition turned on in Frigate.",
                    rules.onlyUnknownPeople,
                ) { save(rules.copy(onlyUnknownPeople = it)) }
                SnoozeSection(rules) { save(it) }

                Text(
                    "Cooldown per camera",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    COOLDOWNS.forEach { (sec, label) ->
                        FilterChip(rules.cooldownSeconds == sec, { save(rules.copy(cooldownSeconds = sec)) }, label = { Text(label) })
                    }
                }
                SectionHeader("Cameras")
            }

            val camList = cams.data
            if (camList == null) item { LoadingOrError(cams) }
            else items(camList, key = { "cam-$it" }) { cam ->
                SwitchRow(cam.prettyName(), null, cam !in rules.mutedCameras) { on ->
                    save(rules.copy(mutedCameras = if (on) rules.mutedCameras - cam else rules.mutedCameras + cam))
                }
            }

            item { SectionHeader("Objects") }
            val labels = (COMMON_LABELS + seenLabels.data.orEmpty() + rules.mutedLabels).distinct().sorted()
            items(labels, key = { "label-$it" }) { label ->
                SwitchRow(label.prettyName(), null, label !in rules.mutedLabels) { on ->
                    save(rules.copy(mutedLabels = if (on) rules.mutedLabels - label else rules.mutedLabels + label))
                }
            }

            item {
                Spacer(Modifier.size(16.dp))
                OutlinedButton(onClick = { Notifier.test(ctx) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                    Text("Send a test notification")
                }
                TextButton(onClick = { ctx.startActivity(appNotificationSettings(ctx)) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("Sound, vibration & lock-screen options")
                }
                Text(
                    "Alerts arrive whenever your phone can reach Frigate. That means at home for now, and anywhere once remote access is set up.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (subtitle != null) { { Text(subtitle) } } else null,
        trailingContent = { Switch(checked, onChange) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

private fun ignoresBatteryOptimizations(ctx: Context): Boolean =
    ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@SuppressLint("BatteryLife") // sideloaded personal app; the exemption is the point
private fun requestIgnoreBattery(ctx: Context) {
    runCatching {
        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
    }.onFailure {
        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}

private fun appNotificationSettings(ctx: Context) =
    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)

private val SNOOZES = listOf(30 to "30 min", 60 to "1 h", 240 to "4 h", 480 to "8 h")
private val untilFmt = java.time.format.DateTimeFormatter.ofPattern("h:mm a")

private fun untilText(ms: Long): String =
    untilFmt.format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()))

@Composable
private fun SnoozeSection(rules: AlertRules, onChange: (AlertRules) -> Unit) {
    val now = System.currentTimeMillis()
    val r = rules.withoutExpiredSnoozes(now)
    Text(
        "Snooze",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp),
    )
    if (r.snoozeAllUntil > now) {
        ListItem(
            headlineContent = { Text("All alerts snoozed until ${untilText(r.snoozeAllUntil)}") },
            trailingContent = { TextButton(onClick = { onChange(r.copy(snoozeAllUntil = 0)) }) { Text("Resume") } },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    } else {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SNOOZES.forEach { (min, label) ->
                FilterChip(false, { onChange(r.copy(snoozeAllUntil = now + min * 60_000L)) }, label = { Text("All · $label") })
            }
        }
    }
    r.snoozedCameras.forEach { (cam, until) ->
        ListItem(
            headlineContent = { Text("${cam.prettyName()} snoozed until ${untilText(until)}") },
            trailingContent = { TextButton(onClick = { onChange(r.copy(snoozedCameras = r.snoozedCameras - cam)) }) { Text("Resume") } },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
    Text(
        "Tip: each alert notification also has Snooze buttons.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}
