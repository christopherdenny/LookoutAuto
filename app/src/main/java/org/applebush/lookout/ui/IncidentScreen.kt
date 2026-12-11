package org.applebush.lookout.ui

import androidx.annotation.OptIn as AndroidXOptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import org.applebush.lookout.data.Incident
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.buildIncident
import org.applebush.lookout.data.prettyName
import kotlin.math.abs

/** Every camera that saw the same activity, playing side by side on one shared timeline. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncidentScreen(repo: Repo, reviewId: String, onBack: () -> Unit) {
    val loader = rememberLoader(reviewId) {
        val seed = repo.findReviewById(reviewId) ?: error("Review not found")
        repo.buildIncident(seed)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(loader.data?.title ?: "Incident", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        val incident = loader.data
        if (incident == null) {
            LoadingOrError(loader, Modifier.padding(pad))
        } else {
            IncidentPlayers(repo, incident, Modifier.padding(pad))
        }
    }
}

@AndroidXOptIn(UnstableApi::class)
@Composable
private fun IncidentPlayers(repo: Repo, incident: Incident, modifier: Modifier) {
    val ctx = LocalContext.current
    val tiles = incident.cameras.take(Incident.MAX_TILES)
    // Same start/end for every camera, so all clips line up on the same clock.
    val clipStart = incident.start - 3
    val clipEnd = incident.end + 3

    val players = remember(incident) {
        tiles.associateWith { cam ->
            ExoPlayer.Builder(ctx)
                .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.http)))
                .build()
                .apply {
                    setMediaItem(MediaItem.fromUri(repo.clipUrl(cam, clipStart, clipEnd)))
                    volume = 0f
                    prepare()
                    playWhenReady = true
                }
        }
    }
    var failed by remember(incident) { mutableStateOf(setOf<String>()) }
    DisposableEffect(players) {
        val listeners = players.map { (cam, p) ->
            val l = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { failed = failed + cam }
            }
            p.addListener(l)
            p to l
        }
        onDispose { listeners.forEach { (p, l) -> p.removeListener(l); p.release() } }
    }

    var focused by remember(incident) { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(true) }
    var position by remember { mutableFloatStateOf(0f) }
    var duration by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }

    // The first working camera is the clock; nudge the others back into step if they drift.
    LaunchedEffect(players) {
        while (true) {
            val master = players.entries.firstOrNull { it.key !in failed }?.value
            if (master != null) {
                if (!dragging) position = master.currentPosition.toFloat()
                if (master.duration > 0) duration = master.duration.toFloat()
                players.forEach { (cam, p) ->
                    if (p !== master && cam !in failed && abs(p.currentPosition - master.currentPosition) > 400) {
                        p.seekTo(master.currentPosition)
                    }
                }
            }
            delay(500)
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // Path: where the object went, in order.
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            incident.path.forEachIndexed { i, (cam, t) ->
                if (i > 0) Text("  →  ", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column {
                    Text(cam.prettyName(), fontWeight = FontWeight.SemiBold)
                    Text(epochToTime(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (incident.cameras.size > tiles.size) {
            Text(
                "Showing the first ${tiles.size} of ${incident.cameras.size} cameras.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        // Tiles: tap one to enlarge it; tap again to go back to the grid.
        val big = focused
        if (big != null) {
            Tile(big, players.getValue(big), big in failed, selected = true, Modifier.fillMaxWidth()) { focused = null }
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.filter { it != big }.forEach { cam ->
                    Tile(cam, players.getValue(cam), cam in failed, selected = false, Modifier.weight(1f)) { focused = cam }
                }
            }
        } else {
            tiles.chunked(2).forEach { row ->
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { cam ->
                        Tile(cam, players.getValue(cam), cam in failed, selected = false, Modifier.weight(1f)) {
                            focused = if (tiles.size > 1) cam else null
                        }
                    }
                    if (row.size == 1 && tiles.size > 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.padding(4.dp))
            }
        }

        // One set of controls for every camera.
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                playing = !playing
                players.values.forEach { it.playWhenReady = playing }
            }) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play") }
            Slider(
                value = position.coerceIn(0f, duration),
                valueRange = 0f..duration.coerceAtLeast(1f),
                onValueChange = { dragging = true; position = it },
                onValueChangeFinished = {
                    players.values.forEach { it.seekTo(position.toLong()) }
                    dragging = false
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(epochToTime(clipStart + position / 1000.0), style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Matched by time, object and linked cameras" +
                (if (incident.names.isNotEmpty()) " · names from face recognition" else "") +
                ". Change which cameras link in Settings.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@AndroidXOptIn(UnstableApi::class)
@Composable
private fun Tile(
    camera: String,
    player: ExoPlayer,
    failed: Boolean,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Column(modifier.padding(vertical = 4.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black)
                .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (failed) {
                Text("No recording", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            } else {
                AndroidView(
                    factory = {
                        PlayerView(it).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            this.player = player
                        }
                    },
                    update = { it.player = player },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Text(camera.prettyName(), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
    }
}
