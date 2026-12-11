package org.applebush.lookout.ui

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.MediaStore
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.OptIn as AndroidXOptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName
import org.applebush.lookout.auto.CAR_APP
import java.io.File

// ---- Immersive mode -----------------------------------------------------------

/**
 * While composed: hides status + navigation bars (swipe from an edge to peek), draws into the
 * camera cutout, keeps the screen on, and rotates with the phone even if rotation lock is on.
 * Everything is restored when the screen is left.
 */
@Composable
fun Immersive() {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity.window
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prevCutout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window.attributes.layoutInDisplayCutoutMode else 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val prevOrientation = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR

        onDispose {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = prevCutout }
            }
            activity.requestedOrientation = prevOrientation
        }
    }
}

private tailrec fun Context.findActivity(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> error("No Activity in context")
}

fun isOnWifi(ctx: Context): Boolean {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
}

// ---- Pinch / double-tap zoom ----------------------------------------------------

class ZoomState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    val zoomed: Boolean get() = scale > 1.01f
    fun reset() { scale = 1f; offset = Offset.Zero }

    fun clamp(o: Offset, w: Float, h: Float): Offset {
        val mx = (scale - 1f) * w / 2f
        val my = (scale - 1f) * h / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
}

/** Applies the zoom. Kept separate from the gestures so it can wrap a video surface. */
fun Modifier.zoomTransform(state: ZoomState): Modifier = this.graphicsLayer {
    scaleX = state.scale
    scaleY = state.scale
    translationX = state.offset.x
    translationY = state.offset.y
}

/**
 * Pinch to zoom (up to 6x), drag to pan while zoomed, double-tap to zoom into a spot / back out.
 * One-finger swipes at 1x are left alone so the pager can switch cameras.
 */
fun Modifier.zoomGestures(state: ZoomState, onTap: () -> Unit): Modifier = this
    .pointerInput(state) {
        detectTapGestures(
            onTap = { onTap() },
            onDoubleTap = { p ->
                if (state.zoomed) state.reset() else {
                    state.scale = 2.5f
                    val c = Offset(size.width / 2f, size.height / 2f)
                    state.offset = state.clamp((c - p) * state.scale, size.width.toFloat(), size.height.toFloat())
                }
            },
        )
    }
    .pointerInput(state) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                val fingers = event.changes.count { it.pressed }
                if (fingers > 1 || state.zoomed) {
                    state.scale = (state.scale * event.calculateZoom()).coerceIn(1f, 6f)
                    state.offset = if (!state.zoomed) Offset.Zero
                    else state.clamp(state.offset + event.calculatePan(), size.width.toFloat(), size.height.toFloat())
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }

// ---- Live video (go2rtc RTSP restream) --------------------------------------------

/**
 * Real-time video from Frigate's go2rtc restream. Uses a TextureView (not a SurfaceView) so the
 * pinch-zoom transform applies to the picture. Tuned for low latency over local Wi-Fi.
 */
@AndroidXOptIn(UnstableApi::class)
@Composable
private fun LiveVideo(
    repo: Repo,
    camera: String,
    muted: Boolean,
    modifier: Modifier,
    onPlaying: () -> Unit,
    onFailed: (String) -> Unit,
    /** reostream MPEG-TS URL and session cookie for a battery camera; null = go2rtc RTSP. */
    reostream: Pair<String, String>? = null,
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
                if (reostream != null) {
                    // Signed-in MPEG-TS from reostream's control page: this is what wakes the camera.
                    val http = OkHttpDataSource.Factory(repo.reoHttp)
                        .setDefaultRequestProperties(mapOf("Cookie" to reostream.second))
                    ProgressiveMediaSource.Factory(http)
                        .createMediaSource(MediaItem.fromUri(reostream.first))
                } else {
                    RtspMediaSource.Factory()
                        .setForceUseRtpTcp(true) // steadier than UDP on Wi-Fi
                        .setTimeoutMs(30_000)
                        .createMediaSource(MediaItem.fromUri(repo.rtspUrl(camera)))
                }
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

// ---- Fullscreen live camera -------------------------------------------------------

@Composable
fun FullscreenCameraScreen(
    repo: Repo,
    startCamera: String,
    onBack: () -> Unit,
    onOpenActivity: (String) -> Unit,
) {
    Immersive()
    val ctx = LocalContext.current
    val live by repo.live.collectAsStateWithLifecycle()
    // Car: live video over the car's cellular link too (it goes through Tailscale either way).
    val wifi = remember { CAR_APP || isOnWifi(ctx) }
    val videoAllowed = live.enabled && wifi

    var current by rememberSaveable { mutableStateOf(startCamera) }
    var muted by rememberSaveable { mutableStateOf(true) }
    val stats = rememberLoader("fullscreen") { repo.stats() }
    val viewOnly = rememberLoader(stats.data?.cameras?.keys) {
        stats.data?.cameras?.keys?.let { repo.viewOnlyCameras(it) }.orEmpty()
    }
    // Wait for both the Frigate cameras and the go2rtc-only streams before building the pager.
    // Otherwise the pager falls back to page 0, and the camera the
    // user tapped gets replaced by the first Frigate camera.
    val statsCams = stats.data?.cameras
    val viewOnlyReady = viewOnly.data != null || viewOnly.error != null
    val cameras = if (statsCams == null || !viewOnlyReady) {
        listOf(current)
    } else {
        val list = (statsCams.filter { it.value.online || it.key == current }.keys.toList() +
            viewOnly.data.orEmpty()).distinct()
        if (current in list) list else listOf(current) + list
    }
    var playing by remember { mutableStateOf(setOf<String>()) }
    var failed by remember { mutableStateOf(mapOf<String, String>()) }
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(controls, current) {
        if (controls) { delay(3_500); controls = false }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        key(cameras) {
            val zooms = remember { cameras.map { ZoomState() } }
            val pager = rememberPagerState(initialPage = cameras.indexOf(current).coerceAtLeast(0)) { cameras.size }
            LaunchedEffect(pager.settledPage) {
                current = cameras[pager.settledPage]
                zooms.forEachIndexed { i, z -> if (i != pager.settledPage) z.reset() }
            }
            HorizontalPager(
                state = pager,
                userScrollEnabled = !zooms[pager.currentPage].zoomed,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val cam = cameras[page]
                val isLive = cam in playing
                val battery = repo.isBatteryCamera(cam)
                Box(Modifier.fillMaxSize().clipToBounds()) {
                    Box(Modifier.fillMaxSize().zoomTransform(zooms[page])) {
                        if (!isLive && battery) {
                            // Don't poll snapshots from a battery camera; just wait for the stream.
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (cam in failed) Text(
                                    "Camera didn't respond\n${failed[cam]}", color = Color.Gray,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                                else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = Color.White)
                                    Spacer(Modifier.height(12.dp))
                                    Text("Waking camera…", color = Color(0xCCFFFFFF))
                                }
                            }
                        } else if (!isLive) {
                            CameraFrame(
                                repo, cam, height = 720, intervalMs = 250,
                                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                            )
                        }
                        val active = (videoAllowed || (battery && live.enabled)) && page == pager.settledPage && cam !in failed
                        val useReo = battery && repo.reostreamConfigured
                        // For battery cameras, sign in to reostream first; that stream wakes the camera.
                        var reo by remember(cam, active) { mutableStateOf<Pair<String, String>?>(null) }
                        if (active && useReo) {
                            LaunchedEffect(cam) {
                                runCatching { repo.reostreamLive(cam) }
                                    .onSuccess { reo = it }
                                    .onFailure { e -> failed = failed + (cam to (e.message ?: "reostream sign-in failed")) }
                            }
                        }
                        if (active && (!useReo || reo != null)) {
                            LiveVideo(
                                repo, cam, muted,
                                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (isLive) 1f else 0f },
                                onPlaying = { playing = playing + cam },
                                onFailed = { why ->
                                    if (useReo) repo.forgetReostreamSession()
                                    failed = failed + (cam to why); playing = playing - cam
                                },
                                reostream = if (useReo) reo else null,
                            )
                        }
                    }
                    // Gesture layer on top, so taps and pinches work over the video surface too.
                    Box(Modifier.fillMaxSize().zoomGestures(zooms[page]) { controls = !controls })
                }
            }
        }

        val subtitle = when {
            current in playing -> "Live video · swipe for other cameras"
            !live.enabled -> "Snapshots (~4 fps) · live video is off in Settings"
            !wifi -> "Snapshots (~4 fps) · live video works on Wi-Fi"
            current in failed -> "Snapshots · live video unavailable (${failed[current]})"
            else -> "Connecting to live video…"
        }
        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopStart)) {
            TopOverlay(
                title = current.prettyName(),
                subtitle = subtitle,
                onBack = onBack,
                action = {
                    if (current in playing) {
                        IconButton(onClick = { muted = !muted }) {
                            Icon(
                                if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                                if (muted) "Unmute" else "Mute", tint = Color.White,
                            )
                        }
                    }
                    if (current !in repo.viewOnlyNames) IconButton(onClick = { onOpenActivity(current) }) {
                        Icon(Icons.Outlined.History, "Recent activity", tint = Color.White)
                    }
                },
            )
        }
    }
}

@Composable
private fun TopOverlay(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    action: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
            subtitle?.let { Text(it, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.bodySmall, maxLines = 1) }
        }
        action()
    }
}

// ---- Fullscreen clip player (with save / share) --------------------------------------

@AndroidXOptIn(UnstableApi::class)
@Composable
fun ClipScreen(repo: Repo, url: String, title: String, onBack: () -> Unit) {
    Immersive()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember(url) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(repo.http)))
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(url))
                prepare()
                playWhenReady = true
            }
    }
    var error by remember(url) { mutableStateOf<String?>(null) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = "This recording isn't available yet. Frigate saves video in short chunks, " +
                    "so very new events can take 10–20 seconds to become playable."
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    var controlsVisible by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    fun export(save: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val result = runCatching {
                val file = downloadClip(repo, context, url, title)
                withContext(Dispatchers.Main) {
                    if (save) saveToGallery(context, file) else shareFile(context, file)
                }
            }
            busy = false
            result.exceptionOrNull()?.let {
                Toast.makeText(context, "Couldn't get the clip: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    this.player = player
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { v -> controlsVisible = v == View.VISIBLE }
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        error?.let { msg ->
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(msg, color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Button(onClick = {
                    error = null
                    player.setMediaItem(MediaItem.fromUri(url))
                    player.prepare()
                    player.play()
                }) { Text("Retry") }
            }
        }
        AnimatedVisibility(controlsVisible || error != null || busy, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopStart)) {
            TopOverlay(
                title = title, subtitle = null, onBack = onBack,
                action = {
                    if (busy) {
                        CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), color = Color.White, strokeWidth = 2.dp)
                    } else if (!CAR_APP) { // nothing to save or share to on a head unit
                        IconButton(onClick = { export(save = true) }) { Icon(Icons.Outlined.Download, "Save to phone", tint = Color.White) }
                        IconButton(onClick = { export(save = false) }) { Icon(Icons.Outlined.Share, "Share", tint = Color.White) }
                    }
                },
            )
        }
    }
}

private fun clipFileName(title: String): String {
    val safe = title.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(40).ifEmpty { "clip" }
    return "lookout-$safe-${System.currentTimeMillis() / 1000}.mp4"
}

private suspend fun downloadClip(repo: Repo, ctx: Context, url: String, title: String): File = withContext(Dispatchers.IO) {
    val dir = File(ctx.cacheDir, "clips").apply { mkdirs() }
    val dayAgo = System.currentTimeMillis() - 86_400_000L
    dir.listFiles()?.forEach { if (it.lastModified() < dayAgo) it.delete() } // tidy old shares
    File(dir, clipFileName(title)).also { repo.downloadTo(url, it) }
}

private fun shareFile(ctx: Context, file: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("video/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share clip"))
}

private suspend fun saveToGallery(ctx: Context, file: File) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        shareFile(ctx, file) // older Android: hand it to Files/Drive instead
        return
    }
    withContext(Dispatchers.IO) {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Lookout")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("Gallery refused the file")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
    Toast.makeText(ctx, "Saved to Movies/Lookout", Toast.LENGTH_SHORT).show()
}
