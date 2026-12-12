package org.applebush.lookout.auto

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.applebush.lookout.ui.SectionHeader
import org.applebush.lookout.ui.Panel
import org.applebush.lookout.ui.KeyValue

/** Right-side margin that keeps content clear of the car screen's curved edge. */
val CAR_EDGE_INSET = 80.dp

/**
 * First-run screen: join this car to the tailnet. Shown until [Tunnel.joined] is true.
 * Same flow as PlexAuto: scan a QR code with your phone and approve with a tailnet admin account,
 * or paste a tagged auth key.
 */
@Composable
fun CarSetupScreen() {
    val ctx = LocalContext.current
    val store = remember { CarStore(ctx) }
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(store.nodeName) }
    var frigate by remember { mutableStateOf(store.frigateHost) }
    var key by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Not connected yet. Use your phone, or paste an auth key.") }
    var link by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val busy = job?.isActive == true

    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun connect(authKey: String) {
        val n = name.trim().ifEmpty { "lookout-car" }
        val f = frigate.trim()
        if (f.isEmpty()) { status = "Enter the Frigate server's Tailscale address first."; return }
        job?.cancel()
        job = scope.launch {
            link = null
            status = "Starting Tailscale…"
            try {
                Tunnel.cancel() // drop an earlier, unfinished attempt
                store.nodeName = n
                store.frigateHost = f
                Tunnel.start(ctx, authKey)
                var shown = ""
                repeat(450) { // about 15 minutes
                    val (state, url) = Tunnel.loginState(ctx, interactive = authKey.isBlank())
                    when {
                        state == "Running" -> { status = "Connected."; return@launch }
                        state == "NeedsLogin" && url.isNotEmpty() && url != shown -> {
                            shown = url
                            link = url
                            status = "Scan this with your phone's camera, sign in to Tailscale with your admin " +
                                "account, and tap Connect. The car joins as tag:lookoutauto."
                        }
                        state == "NeedsLogin" && authKey.isNotBlank() ->
                            status = "Tailscale didn't accept the key. ${Tunnel.lastError()}".trim()
                        state == "Error" -> status = "Tailscale error: $url"
                    }
                    delay(2_000)
                }
                status = "Timed out waiting for approval. Try again."
                link = null
            } catch (e: Exception) {
                status = "Couldn't start Tailscale: ${e.message}"
            }
        }
    }

    // Surface: gives the text its light-on-dark colour (without it, untinted text is black).
    // safeDrawingPadding + wide side margins keep everything off the screen's curved edges.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val url = link
        if (url != null) {
            QrPanel(url, status) { job?.cancel(); job = null; link = null; status = "Cancelled." }
        } else {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 64.dp, vertical = 24.dp),
            ) {
                Text("Lookout", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "Connect this car to your tailnet. Do this while parked, with your phone.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Column(Modifier.widthIn(max = 720.dp)) {
                    OutlinedTextField(
                        name, { name = it }, label = { Text("Car name on the tailnet") },
                        supportingText = { Text("For example lookout-blazer or lookout-equinox") },
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        frigate, { frigate = it }, label = { Text("Frigate server's Tailscale address") },
                        supportingText = { Text("The 100.x address your phones use") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { connect("") }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        Text("Connect with phone")
                    }
                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        key, { key = it }, label = { Text("Or paste an auth key (tskey-auth-…)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { connect(key) },
                        enabled = !busy && key.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) { Text("Connect with key") }
                    if (busy) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { job?.cancel(); job = null; status = "Cancelled." },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Cancel") }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(status, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

/** Phone sign-in: the QR code on its own, centred, well clear of the screen's edges. */
@Composable
private fun QrPanel(url: String, status: String, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 64.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val qr = remember(url) { qrBitmap(url, 720) }
        Image(
            qr.asImageBitmap(), "Tailscale sign-in QR code",
            Modifier.size(320.dp).background(Color.White).padding(12.dp),
        )
        Spacer(Modifier.width(48.dp))
        Column(Modifier.widthIn(max = 520.dp)) {
            Text("Scan with your phone", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text(status, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Text(
                "Or open this link on your phone:",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(url, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(24.dp))
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/** Tailscale section on the Settings screen. */
@Composable
fun CarTailscaleSettings(onRemoved: suspend () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { CarStore(ctx) }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf("…") }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            state = runCatching { Tunnel.loginState(ctx).first }.getOrDefault("Error")
            delay(5_000)
        }
    }
    SectionHeader("Tailscale")
    Panel {
        KeyValue("This car", store.nodeName)
        KeyValue("Frigate server", store.frigateHost)
        KeyValue(
            "Status",
            when (state) {
                "Running" -> "Connected"
                "NeedsLogin" -> "Needs sign-in (remove and connect again)"
                "Starting", "NoState" -> "Connecting…"
                else -> state
            },
        )
        val err = Tunnel.lastError()
        if (state != "Running" && err.isNotBlank()) KeyValue("Last error", err)
    }
    OutlinedButton(
        onClick = {
            removing = true
            scope.launch {
                runCatching { Tunnel.forget(ctx) }
                onRemoved()
                removing = false
            }
        },
        enabled = !removing,
        modifier = Modifier.padding(horizontal = 16.dp),
    ) { Text(if (removing) "Removing…" else "Remove this car from the tailnet") }
    Text(
        "Also delete \"${store.nodeName}\" under Machines in the Tailscale admin console.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

/** Black-on-white QR code, sized for reading off a car screen. */
private fun qrBitmap(text: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}
