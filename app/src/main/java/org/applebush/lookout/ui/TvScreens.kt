package org.applebush.lookout.ui

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidXOptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName

// The TV (Nvidia Shield) side of Lookout: view-only, driven by the remote's D-pad.
// Shared screens (Events, Reviews, incidents, Status, Settings, clips) are reused as-is;
// this file only replaces the camera wall and the fullscreen view.

// ---- Focus highlight ------------------------------------------------------------

/**
 * On a TV there's no touch, so you have to see where the remote's focus is. Material's default
 * focus tint is faint; this makes every button, row and chip light up clearly when focused.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvFocusLook(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalRippleConfiguration provides RippleConfiguration(
            color = Color.White,
            rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.30f, hoveredAlpha = 0.08f, pressedAlpha = 0.24f),
        ),
        content = content,
    )
}

// ---- Camera wall --------------------------------------------------------------------

@Composable
fun TvCamerasScreen(
    repo: Repo,
    baseUrl: String,
    onOpenCamera: (String) -> Unit,
    onOpenReviews: () -> Unit,
    onSettings: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val stats = rememberLoader("stats") { repo.stats() }
    val away = rememberLoader("away") {
        val since = repo.lastSeen.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000.0 - 12 * 3600)
        since to repo.reviews(severity = null, includeReviewed = false, after = since)
    }
    var dismissed by remember { mutableStateOf(false) }
    val hiddenViewOnly by repo.hiddenViewOnly.collectAsStateWithLifecycle()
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
            if (++tick % 6 == 0) stats.refresh()
        }
    }

    // Put the remote's focus back on the camera you last opened (or the first one).
    var lastOpened by rememberSaveable { mutableStateOf<String?>(null) }
    val tileFocus = remember { FocusRequester() }
    val cams = stats.data?.cameras
    val names = cams?.keys?.toList().orEmpty() + viewOnly.data.orEmpty()
    val focusTarget = lastOpened?.takeIf { it in names } ?: names.firstOrNull()
    LaunchedEffect(focusTarget) {
        if (focusTarget != null) {
            delay(100)
            runCatching { tileFocus.requestFocus() }
        }
    }
    val open: (String) -> Unit = { lastOpened = it; onOpenCamera(it) }

    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 40.dp, top = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Cameras", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Text(baseUrl, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
        }
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            val awayData = away.data
            if (!dismissed && awayData != null && awayData.second.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val items = awayData.second
                    val alerts = items.count { it.severity == "alert" }
                    val where = items.map { it.camera.prettyName() }.distinct().take(3).joinToString(", ")
                    Banner(
                        title = "While you were away",
                        body = "$alerts alerts · ${items.size - alerts} detections · $where · since ${epochToTime(awayData.first)}",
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
                    val now = active.data?.get(name)
                    TvCameraTile(
                        label = name.prettyName(),
                        detail = now?.title,
                        dot = when {
                            !cs.online -> Color.Gray
                            now != null -> AlertRed
                            else -> GoodGreen
                        },
                        focusRequester = tileFocus.takeIf { name == focusTarget },
                        onClick = { open(name) },
                    ) {
                        if (cs.online) {
                            CameraFrame(repo, name, height = 360, intervalMs = 5_000, modifier = Modifier.fillMaxSize())
                        } else {
                            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                                Text("Offline", color = AlertRed)
                            }
                        }
                    }
                }
                items(viewOnly.data.orEmpty(), key = { "vo-$it" }) { name ->
                    val isPowered = name in powered
                    TvCameraTile(
                        label = name.prettyName(),
                        detail = if (isPowered) "View only" else "Battery",
                        dot = null,
                        focusRequester = tileFocus.takeIf { name == focusTarget },
                        onClick = { open(name) },
                    ) {
                        if (isPowered) {
                            CameraFrame(repo, name, height = 360, intervalMs = 15_000, modifier = Modifier.fillMaxSize())
                        } else {
                            // Battery camera: never poll it from the wall. It wakes only when opened.
                            Box(
                                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Outlined.BatteryChargingFull, null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(32.dp),
                                    )
                                    Text("Press OK for live view", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvCameraTile(
    label: String,
    detail: String?,
    dot: Color?,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    picture: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) 1.05f else 1f, label = "tileScale")
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clip(shape)
            .then(if (focused) Modifier.border(4.dp, Color.White, shape) else Modifier)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        picture()
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dot != null) {
                Dot(dot)
                Spacer(Modifier.width(8.dp))
            }
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = Color.White, maxLines = 1)
            if (detail != null) {
                Spacer(Modifier.width(8.dp))
                Text(detail, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    color = if (dot == AlertRed) AlertRed else Color(0xCCFFFFFF))
            }
        }
    }
}

// ---- Fullscreen live view, remote-controlled -----------------------------------------

/**
 * Remote controls:
 *  - Left / Right: previous / next camera
 *  - OK: zoom 1x → 2x → 3x → back to 1x
 *  - While zoomed: arrows move around the picture; Back zooms out
 *  - Down (not zoomed): recent activity for this camera
 *  - Play/Pause: sound on / off
 */
@Composable
fun TvFullscreenScreen(
    repo: Repo,
    startCamera: String,
    onBack: () -> Unit,
    onOpenActivity: (String) -> Unit,
) {
    Immersive()
    val ctx = LocalContext.current
    val live by repo.live.collectAsStateWithLifecycle()
    val onNetwork = remember { isOnWifi(ctx) } // Wi-Fi or Ethernet
    val videoAllowed = live.enabled && onNetwork

    var current by rememberSaveable { mutableStateOf(startCamera) }
    var muted by rememberSaveable { mutableStateOf(true) }
    val stats = rememberLoader("tv-fullscreen") { repo.stats() }
    val viewOnly = rememberLoader(stats.data?.cameras?.keys) {
        stats.data?.cameras?.keys?.let { repo.viewOnlyCameras(it) }.orEmpty()
    }
    val cameras = (stats.data?.cameras?.filter { it.value.online || it.key == current }?.keys?.toList()
        ?.plus(viewOnly.data.orEmpty()))
        ?.distinct()
        ?: listOf(current)
    var playing by remember { mutableStateOf(setOf<String>()) }
    var failed by remember { mutableStateOf(mapOf<String, String>()) }

    var overlay by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    LaunchedEffect(poke) { overlay = true; delay(4_000); overlay = false }

    val zoom = remember(current) { ZoomState() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    BackHandler(enabled = zoom.zoomed) { zoom.reset(); poke++ }

    fun move(delta: Int) {
        if (cameras.size < 2) return
        val i = cameras.indexOf(current).coerceAtLeast(0)
        val next = cameras[(i + delta).mod(cameras.size)]
        playing = emptySet()
        failed = failed - next // give live video another try when you come back to a camera
        current = next
    }
    fun pan(dx: Float, dy: Float) {
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        zoom.offset = zoom.clamp(zoom.offset + Offset(dx * w * 0.2f, dy * h * 0.2f), w, h)
    }
    fun cycleZoom() {
        val old = zoom.scale
        val new = when {
            old < 1.5f -> 2f
            old < 2.5f -> 3f
            else -> 1f
        }
        if (new == 1f) { zoom.reset(); return }
        zoom.scale = new
        zoom.offset = zoom.clamp(zoom.offset * (new / old), size.width.toFloat(), size.height.toFloat())
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onSizeChanged { size = it }
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val repeat = e.nativeKeyEvent.repeatCount > 0
                val handled = when (e.key) {
                    Key.DirectionLeft -> { if (zoom.zoomed) pan(1f, 0f) else if (!repeat) move(-1); true }
                    Key.DirectionRight -> { if (zoom.zoomed) pan(-1f, 0f) else if (!repeat) move(1); true }
                    Key.DirectionUp -> { if (zoom.zoomed) pan(0f, 1f); true }
                    Key.DirectionDown -> {
                        if (zoom.zoomed) pan(0f, -1f)
                        else if (!repeat && current !in repo.viewOnlyNames) onOpenActivity(current)
                        true
                    }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (!repeat) cycleZoom(); true }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { if (!repeat) muted = !muted; true }
                    else -> false
                }
                if (handled) poke++
                handled
            }
            .focusable(),
    ) {
        key(current) {
            val cam = current
            val isLive = cam in playing
            val battery = repo.isBatteryCamera(cam)
            Box(Modifier.fillMaxSize().clipToBounds()) {
                Box(Modifier.fillMaxSize().zoomTransform(zoom)) {
                    if (!isLive && battery) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (cam in failed) Text("Camera didn't respond", color = Color.Gray)
                            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(color = Color.White)
                                Spacer(Modifier.height(12.dp))
                                Text("Waking camera…", color = Color(0xCCFFFFFF))
                            }
                        }
                    } else if (!isLive) {
                        CameraFrame(
                            repo, cam, height = 1080, intervalMs = 250,
                            contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if ((videoAllowed || (battery && live.enabled)) && cam !in failed) {
                        TvLiveVideo(
                            repo, cam, muted,
                            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (isLive) 1f else 0f },
                            onPlaying = { playing = playing + cam },
                            onFailed = { why -> failed = failed + (cam to why); playing = playing - cam },
                        )
                    }
                }
            }
        }

        val position = cameras.indexOf(current).takeIf { it >= 0 }?.let { "${it + 1} of ${cameras.size}" }
        val status = when {
            current in playing -> if (muted) "Live" else "Live · sound on"
            !live.enabled -> "Snapshots · live video is off in Settings"
            !onNetwork -> "Snapshots · no network connection"
            current in failed -> "Snapshots · live video unavailable (${failed[current]})"
            else -> "Connecting to live video…"
        }
        val hint = if (zoom.zoomed) "Arrows move around  ·  OK zooms  ·  Back zooms out"
        else buildString {
            append("◀ ▶ cameras  ·  OK zoom")
            if (current !in repo.viewOnlyNames) append("  ·  ▼ recent activity")
            append("  ·  ⏯ sound")
        }

        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopStart)) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                    .padding(horizontal = 48.dp, vertical = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(current.prettyName(), color = Color.White, style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(status, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                }
                position?.let { Text(it, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.titleMedium) }
            }
        }
        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Box(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .padding(horizontal = 48.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(hint, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** go2rtc RTSP restream, same tuning as the phone's live view. */
@AndroidXOptIn(UnstableApi::class)
@Composable
private fun TvLiveVideo(
    repo: Repo,
    camera: String,
    muted: Boolean,
    modifier: Modifier,
    onPlaying: () -> Unit,
    onFailed: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val playing by rememberUpdatedState(onPlaying)
    val failed by rememberUpdatedState(onFailed)
    var aspect by remember(camera) { mutableFloatStateOf(16f / 9f) }
    val player = remember(camera) {
        val lowLatency = DefaultLoadControl.Builder()
            .setBufferDurationsMs(500, 2_000, 250, 250)
            .build()
        ExoPlayer.Builder(ctx).setLoadControl(lowLatency).build().apply {
            setMediaSource(
                RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(8_000)
                    .createMediaSource(MediaItem.fromUri(repo.rtspUrl(camera)))
            )
            volume = 0f
            prepare()
            playWhenReady = true
        }
    }
    LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = playing()
            override fun onPlayerError(error: PlaybackException) = failed(error.errorCodeName)
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { TextureView(it).also { tv -> player.setVideoTextureView(tv) } },
            modifier = Modifier.aspectRatio(aspect),
        )
    }
}

// ---- Alerts placeholder -----------------------------------------------------------

/** Settings links to Alerts; on the TV that's just a note, since alerts are phone-only. */
@Composable
fun TvAlertsInfo(onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        Modifier.fillMaxSize().padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Alerts are phone-only", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text(
            "Lookout on the TV just shows your cameras. Alerts keep working on your phones.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onBack, modifier = Modifier.focusRequester(focus)) { Text("Back") }
    }
}
