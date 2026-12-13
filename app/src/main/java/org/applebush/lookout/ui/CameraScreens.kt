package org.applebush.lookout.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.applebush.lookout.auto.CAR_APP
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CamerasScreen(
    repo: Repo,
    baseUrl: String,
    onOpenCamera: (String) -> Unit,
    onOpenReviews: () -> Unit,
    onSettings: () -> Unit,
    onAlerts: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val twoColumns by repo.gridLayout.collectAsStateWithLifecycle()
    val stats = rememberLoader("stats") { repo.stats() }
    val away = rememberLoader("away") {
        val since = repo.lastSeen.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000.0 - 12 * 3600)
        since to repo.reviews(severity = null, includeReviewed = false, after = since)
    }
    var dismissed by remember { mutableStateOf(false) }

    // Reviews still in progress (no end time yet) = something is happening on that camera right now.
    // Red = activity in progress, or that ended in the last 2 minutes. Most Frigate events last only
    // a few seconds, so "in progress right now" alone is almost never caught by a 5-second refresh.
    val hiddenViewOnly by repo.hiddenViewOnly.collectAsStateWithLifecycle()
    val reolinkSaved by repo.reolinkShortcuts.collectAsStateWithLifecycle()
    // Car: the Reolink app isn't on the head unit; battery cameras play through reostream instead.
    val reolink = if (CAR_APP) emptyList() else reolinkSaved
    val powered by repo.poweredViewOnly.collectAsStateWithLifecycle()
    val viewOnly = rememberLoader(stats.data?.cameras?.keys, hiddenViewOnly) {
        stats.data?.cameras?.keys?.let { repo.viewOnlyCameras(it) }.orEmpty()
    }
    val active = rememberLoader("active") {
        val now = System.currentTimeMillis() / 1000.0
        repo.reviews(severity = null, includeReviewed = true, after = now - 1800)
            .filter { it.endTime == null || it.endTime > now - 120 }
            .sortedByDescending { it.startTime }
            .distinctBy { it.camera }
            .associateBy { it.camera }
    }
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            delay(5_000)
            active.refresh()
            if (++tick % 6 == 0) stats.refresh() // online/offline every 30 s
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    TitleBlock(title = "Cameras", subtitle = baseUrl)
                },
                actions = {
                    if (!CAR_APP) IconButton(onClick = { scope.launch { repo.setGridLayout(!twoColumns) } }) {
                        Icon(if (twoColumns) Icons.Outlined.ViewAgenda else Icons.Outlined.GridView, "Layout")
                    }
                    if (!CAR_APP) IconButton(onClick = onAlerts) { Icon(Icons.Outlined.NotificationsActive, "Alerts") }
                    IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
                },
            )
        },
    ) { pad ->
        val cams = stats.data?.cameras
        // Car: pick the column count that fits every camera on screen at once (no scrolling).
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
        val tiles = (cams?.size ?: 0) + (viewOnly.data?.size ?: 0)
        val car = if (CAR_APP) carGrid(tiles, maxWidth, maxHeight) else null
        val columns = car?.columns ?: if (twoColumns) 2 else 1
        val compact = columns >= 2
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            // Car: exactly as wide as the chosen tiles need, centred, so the grid fills the screen.
            modifier = if (car != null) {
                Modifier.width(car.tileWidth * columns + 12.dp * (columns - 1)).fillMaxHeight().align(Alignment.TopCenter)
            } else Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val awayData = away.data
            if (!CAR_APP && !dismissed && awayData != null && awayData.second.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val items = awayData.second
                    val alerts = items.count { it.severity == "alert" }
                    val cams2 = items.map { it.camera.prettyName() }.distinct().take(3).joinToString(", ")
                    Banner(
                        title = "While you were away",
                        body = "$alerts alerts · ${items.size - alerts} detections\n$cams2 · since ${epochToTime(awayData.first)}",
                        container = MaterialTheme.colorScheme.primaryContainer,
                        onClick = onOpenReviews,
                        trailing = {
                            IconButton(onClick = {
                                dismissed = true
                                scope.launch { repo.setLastSeen(System.currentTimeMillis() / 1000.0) }
                            }) { Icon(Icons.Filled.Close, "Dismiss") }
                        },
                    )
                }
            }
            if (cams == null) {
                item(span = { GridItemSpan(maxLineSpan) }) { LoadingOrError(stats) }
            } else {
                items(cams.entries.toList(), key = { it.key }) { (name, cs) ->
                    Box(
                        Modifier.padding(horizontal = if (compact) 0.dp else 16.dp)
                            .then(if (compact) Modifier.padding(horizontal = 4.dp) else Modifier)
                            .clip(RoundedCornerShape(24.dp))
                            .clickable { onOpenCamera(name) },
                    ) {
                        if (cs.online) {
                            CameraFrame(
                                repo, name, height = if (compact) 240 else 360, intervalMs = 10_000,
                                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                            )
                        } else {
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
                                contentAlignment = Alignment.Center,
                            ) { Text("Offline", color = AlertRed) }
                        }
                        Row(
                            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000))))
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val now = active.data?.get(name)
                            Dot(
                                when {
                                    !cs.online -> Color.Gray
                                    now != null -> AlertRed
                                    else -> GoodGreen
                                },
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                name.prettyName(),
                                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold, color = Color.White,
                            )
                            if (now != null) {
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    now.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AlertRed,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                items(viewOnly.data.orEmpty(), key = { "vo-$it" }) { name ->
                    Box(
                        Modifier.padding(horizontal = if (compact) 4.dp else 16.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .clickable { onOpenCamera(name) },
                    ) {
                        if (name in powered) {
                            CameraFrame(
                                repo, name, height = if (compact) 240 else 360, intervalMs = 15_000,
                                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                            )
                        } else {
                            // Battery camera: never poll it from the grid. It wakes only when opened.
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Outlined.BatteryChargingFull, null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(32.dp),
                                    )
                                    Text("Tap for live view", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Row(
                            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000))))
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                name.prettyName(),
                                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold, color = Color.White,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(if (name in powered) "View only" else "Battery", style = MaterialTheme.typography.labelMedium,
                                color = if (name in powered) Color(0xCCFFFFFF) else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                items(reolink, key = { "rl-$it" }) { name ->
                    ReolinkTile(name, compact = compact, modifier = Modifier.padding(horizontal = if (compact) 4.dp else 16.dp))
                }
            }
        }
        }
    }
}

@Composable
private fun TitleBlock(title: String, subtitle: String) {
    androidx.compose.foundation.layout.Column {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(
    repo: Repo,
    camera: String,
    onBack: () -> Unit,
    onFullscreen: () -> Unit,
    onOpenClip: (url: String, title: String) -> Unit,
) {
    val reviews = rememberLoader(camera) { repo.reviews(severity = null, includeReviewed = true, camera = camera) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(camera.prettyName()) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clickable(onClick = onFullscreen)) {
                    CameraFrame(
                        repo, camera, height = 720, intervalMs = 500,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                    Icon(
                        Icons.Filled.Fullscreen, "Fullscreen", tint = Color.White,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    )
                }
                Text(
                    "Tap the picture for fullscreen",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                SectionHeader("Recent activity")
            }
            val list = reviews.data
            if (list == null) item { LoadingOrError(reviews) }
            else if (list.isEmpty()) item {
                Text("Nothing recent.", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else items(list.take(30), key = { it.id }) { r ->
                ReviewRow(repo, r, onClick = { onOpenClip(repo.reviewClipUrl(r), "${r.title} · ${epochToTime(r.startTime)}") })
            }
        }
    }
}

private class CarGrid(val columns: Int, val tileWidth: Dp)

/**
 * Car: the column count that gives the biggest 16:9 tiles while fitting all [n] cameras in
 * [w] × [h] without scrolling. Tiles are limited by width or by height, whichever is tighter.
 */
private fun carGrid(n: Int, w: Dp, h: Dp, gap: Dp = 12.dp): CarGrid {
    if (n <= 1) return CarGrid(1, minOf(w, h * (16f / 9f)))
    var best = CarGrid(1, 0.dp)
    for (c in 1..minOf(n, 8)) {
        val rows = (n + c - 1) / c
        val byWidth = (w - gap * (c - 1)) / c
        val byHeight = (h - gap * (rows - 1)) / rows * (16f / 9f)
        val tile = minOf(byWidth, byHeight)
        if (tile > best.tileWidth) best = CarGrid(c, tile)
    }
    return best
}
