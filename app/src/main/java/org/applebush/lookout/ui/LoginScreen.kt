package org.applebush.lookout.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.applebush.lookout.data.AuthState
import org.applebush.lookout.auto.CAR_APP
import org.applebush.lookout.auto.CarStore
import org.applebush.lookout.data.Repo

@Composable
fun LoginScreen(repo: Repo, state: AuthState.SignedOut) {
    val p = state.prefill
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Car: Frigate is reached at its tailnet address (the same one entered during car setup).
    val defaultUrl = if (CAR_APP) "https://${CarStore(ctx).frigateHost}:8971" else "https://192.168.5.73:8971"
    var url by remember { mutableStateOf(p.baseUrl ?: defaultUrl) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf(p.certPin ?: "") }
    var cfId by remember { mutableStateOf(p.cfClientId ?: "") }
    var cfSecret by remember { mutableStateOf(p.cfClientSecret ?: "") }
    var advanced by remember { mutableStateOf(pin.isNotBlank() || cfId.isNotBlank()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(state.message) }
    var probed by remember { mutableStateOf<String?>(null) }

    fun submit(withLogin: Boolean) {
        busy = true; message = null
        scope.launch {
            repo.signIn(url, if (withLogin) user else "", pass, cfId, cfSecret, pin)
                .onFailure { message = it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    // Surface: light-on-dark text colour (the title was black on black without it).
    // Car: wider side margins and a max width keep it clear of the screen's curved edge.
    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (CAR_APP) 64.dp else 24.dp, vertical = 24.dp)
            .then(if (CAR_APP) Modifier.widthIn(max = 760.dp) else Modifier),
    ) {
        Text("Lookout", style = MaterialTheme.typography.displaySmall)
        Text("Connect to your Frigate server", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            url, { url = it }, label = { Text("Server URL") },
            supportingText = {
                Text(if (CAR_APP) "Frigate's Tailscale address on port 8971, as set up for this car"
                else "Use the authenticated port 8971, or your Cloudflare hostname")
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            pass, { pass = it }, label = { Text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )

        TextButton(onClick = { advanced = !advanced }) {
            Text(if (advanced) "Hide advanced" else "Advanced: certificate pin, Cloudflare Access")
        }

        if (advanced) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Self-signed certificate", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Frigate's built-in cert isn't trusted by Android. Fetch its fingerprint, compare it with " +
                            "the one on the server, then pin it. Leave blank for a publicly trusted cert (e.g. Cloudflare).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        pin, { pin = it }, label = { Text("SHA-256 fingerprint") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(onClick = {
                        scope.launch {
                            probed = withContext(Dispatchers.IO) { repo.probeCertificate(url) }
                                .fold({ it }, { "Error: ${it.message}" })
                        }
                    }) { Text("Fetch fingerprint from server") }
                    probed?.let { fp ->
                        Text(fp, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        if (!fp.startsWith("Error")) TextButton(onClick = { pin = fp }) { Text("I verified it — pin this") }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text("Cloudflare Access service token", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Only if your tunnel hostname is behind a Zero Trust Access policy.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(cfId, { cfId = it }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        cfSecret, { cfSecret = it }, label = { Text("Client secret") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        message?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(16.dp))
        Button(onClick = { submit(true) }, enabled = !busy && user.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Connecting…" else "Sign in")
        }
        if (!CAR_APP) TextButton(onClick = { submit(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Connect without login (port 5000, LAN only)")
        }
    }
    }
}
