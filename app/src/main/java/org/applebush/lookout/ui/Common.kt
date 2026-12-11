package org.applebush.lookout.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.applebush.lookout.data.Repo
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// ---- Theme ------------------------------------------------------------------

val AlertRed = Color(0xFFF0735F)
val GoodGreen = Color(0xFF8CD9A6)

private val Scheme = darkColorScheme(
    primary = Color(0xFF9BE3B5),
    onPrimary = Color(0xFF00391F),
    primaryContainer = Color(0xFF13502F),
    onPrimaryContainer = Color(0xFFB6F1CB),
    secondaryContainer = Color(0xFF3A4A40),
    onSecondaryContainer = Color(0xFFD5E8DB),
    background = Color(0xFF0F1412),
    onBackground = Color(0xFFDDE4DF),
    surface = Color(0xFF0F1412),
    onSurface = Color(0xFFDDE4DF),
    surfaceVariant = Color(0xFF1B201E),
    onSurfaceVariant = Color(0xFFBFC9C2),
    surfaceContainer = Color(0xFF1B201E),
    surfaceContainerHigh = Color(0xFF242A27),
    error = AlertRed,
)

@Composable
fun LookoutTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)

// ---- Async loading helper ---------------------------------------------------

class Loader<T>(private val scope: CoroutineScope, private val block: suspend () -> T) {
    var data by mutableStateOf<T?>(null)
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)

    fun refresh() {
        scope.launch {
            loading = true
            try {
                data = block(); error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                loading = false
            }
        }
    }
}

@Composable
fun <T> rememberLoader(vararg keys: Any?, block: suspend () -> T): Loader<T> {
    val scope = rememberCoroutineScope()
    val loader = remember(*keys) { Loader(scope, block) }
    LaunchedEffect(loader) { loader.refresh() }
    return loader
}

@Composable
fun LoadingOrError(loader: Loader<*>, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        when {
            loader.loading -> CircularProgressIndicator()
            loader.error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Couldn't load: ${loader.error}", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = loader::refresh) { Text("Retry") }
            }
        }
    }
}

// ---- Self-refreshing camera frame ------------------------------------------

/**
 * Polls latest.jpg and keeps the previous frame on screen until the next one decodes,
 * so there's no flicker. Good enough for a grid (slow) and a "live-ish" view (fast).
 */
@Composable
fun CameraFrame(
    repo: Repo,
    camera: String,
    height: Int,
    intervalMs: Long,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var frame by remember(camera) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(camera) { mutableStateOf(false) }
    LaunchedEffect(camera, height, intervalMs) {
        while (isActive) {
            try {
                val bytes = repo.fetchBytes(repo.snapshotUrl(camera, height))
                frame = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
            delay(intervalMs)
        }
    }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val f = frame
        if (f != null) {
            Image(f, contentDescription = camera, modifier = Modifier.fillMaxSize(), contentScale = contentScale)
        } else if (failed) {
            Icon(Icons.Outlined.VideocamOff, null, tint = Color.Gray, modifier = Modifier.size(40.dp))
        } else {
            CircularProgressIndicator(Modifier.size(28.dp))
        }
    }
}

// ---- Small pieces -------------------------------------------------------------

@Composable
fun Dot(color: Color, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}

@Composable
fun Banner(
    title: String,
    body: String,
    container: Color,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val m = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        .clip(RoundedCornerShape(24.dp)).background(container)
    Row(
        (if (onClick != null) m.then(Modifier.clickableNoRipple(onClick)) else m).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(4.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(key, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.SemiBold)
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit) = this.clickable(onClick = onClick)

// ---- Time formatting ----------------------------------------------------------

private val zone: ZoneId get() = ZoneId.systemDefault()
private val timeFmt = DateTimeFormatter.ofPattern("h:mm:ss a")
private val dayFmt = DateTimeFormatter.ofPattern("EEEE, MMM d")

fun epochToTime(ts: Double): String = timeFmt.format(Instant.ofEpochMilli((ts * 1000).toLong()).atZone(zone))

fun epochToDay(ts: Double): LocalDate = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(zone).toLocalDate()

fun dayLabel(d: LocalDate): String {
    val today = LocalDate.now(zone)
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> dayFmt.format(d)
    }
}

fun formatUptime(seconds: Long): String {
    val d = seconds / 86_400
    val h = (seconds % 86_400) / 3_600
    val m = (seconds % 3_600) / 60
    return when {
        d > 0 -> "$d d $h h"
        h > 0 -> "$h h $m m"
        else -> "$m m"
    }
}
