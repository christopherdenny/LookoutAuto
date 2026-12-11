package org.applebush.lookout.auto

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tsbridge.Tsbridge

/**
 * True in this build: LookoutAuto is the Android Automotive edition of Lookout.
 * The shared Lookout screens check it to skip phone-only features (alerts, sharing,
 * Reolink app shortcuts) and to pause everything while the car shows its driving lock.
 */
const val CAR_APP = true

/** Car-only settings. Nothing secret: the Tailscale identity lives in the app's private tsnet folder. */
class CarStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("car", Context.MODE_PRIVATE)

    var nodeName: String
        get() = prefs.getString("node_name", null) ?: "lookout-car"
        set(v) = prefs.edit().putString("node_name", v).apply()

    /** Frigate's Tailscale address (100.x.y.z or its MagicDNS name). */
    var frigateHost: String
        get() = prefs.getString("frigate_host", null) ?: DEFAULT_FRIGATE_HOST
        set(v) = prefs.edit().putString("frigate_host", v).apply()

    /** This car has joined the tailnet (its node identity is saved). */
    var joined: Boolean
        get() = prefs.getBoolean("joined", false)
        set(v) = prefs.edit().putBoolean("joined", v).apply()

    companion object {
        const val DEFAULT_FRIGATE_HOST = "100.110.130.114"
    }
}

/**
 * The embedded Tailscale node (Go, via gomobile) and its loopback port forwards.
 *
 * Lookout keeps using Frigate's tailnet address (https://100.x.y.z:8971) everywhere the user
 * sees it. [rewrite] and [via] swap that address for the matching 127.0.0.1 forward right
 * before a connection is made, so the rest of the app doesn't change.
 */
object Tunnel {
    private const val TAG = "LookoutAuto/Tunnel"

    /** Frigate (HTTPS), go2rtc RTSP restream, reostream control page. */
    val PORTS = listOf(8971, 8554, 8562)
    const val LOOPBACK = "127.0.0.1"

    @Volatile private var host: String? = null
    @Volatile private var ports: Map<Int, Int> = emptyMap()

    private val _joined = MutableStateFlow(false)
    /** False until this car has joined the tailnet; the app shows the setup screen until then. */
    val joined: StateFlow<Boolean> = _joined.asStateFlow()

    /** Completes once the app has tried to start the tunnel at launch (success or not). */
    private val launched = CompletableDeferred<Unit>()

    fun init(context: Context) {
        _joined.value = CarStore(context).joined
    }

    /** Called at launch: brings the tunnel up if this car is set up, so saved logins work. */
    suspend fun launch(context: Context) {
        try {
            if (CarStore(context).joined) start(context)
        } catch (e: Exception) {
            Log.w(TAG, "Tunnel didn't start: ${e.message}")
        } finally {
            launched.complete(Unit)
        }
    }

    /** Lets the first Frigate connection wait (briefly) until the forwards exist. */
    suspend fun awaitLaunch() {
        withTimeoutOrNull(15_000) { launched.await() }
    }

    val isActive get() = ports.isNotEmpty()

    /**
     * Starts the node and the forwards. Returns immediately; the node connects in the background.
     * [authKey] is only for the first join ("" = phone sign-in); it's never stored.
     */
    suspend fun start(context: Context, authKey: String = "") = withContext(Dispatchers.IO) {
        synchronized(this@Tunnel) {
            if (ports.isNotEmpty()) return@withContext
            val store = CarStore(context)
            val map = Tsbridge.start(
                context.filesDir.absolutePath,
                authKey.trim(),
                store.nodeName,
                store.frigateHost,
                PORTS.joinToString(","),
            )
            ports = map.split(",").mapNotNull { pair ->
                val (remote, local) = pair.split(":").takeIf { it.size == 2 } ?: return@mapNotNull null
                val r = remote.toIntOrNull() ?: return@mapNotNull null
                val l = local.toIntOrNull() ?: return@mapNotNull null
                r to l
            }.toMap()
            host = store.frigateHost
            Log.i(TAG, "Forwards ready for ${PORTS.size} ports")
        }
    }

    /**
     * Sign-in progress: state is Running, NeedsLogin (url = the link to approve), Starting,
     * NoState, Stopped, or Error. [interactive] asks Tailscale for a sign-in link if needed.
     */
    suspend fun loginState(context: Context, interactive: Boolean = false): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val (state, url) = Tsbridge.loginState(interactive).split("|", limit = 2)
                .let { it[0] to it.getOrElse(1) { "" } }
            if (state == "Running" && !_joined.value) {
                CarStore(context).joined = true
                _joined.value = true
                launched.complete(Unit)
            }
            state to url
        }

    fun lastError(): String = runCatching { Tsbridge.lastError() }.getOrDefault("")

    /** Leaves the tailnet and deletes this car's node identity. */
    suspend fun forget(context: Context) = withContext(Dispatchers.IO) {
        synchronized(this@Tunnel) {
            Tsbridge.forget(context.filesDir.absolutePath)
            ports = emptyMap()
            host = null
        }
        CarStore(context).joined = false
        _joined.value = false
    }

    /** Stops a sign-in that was started but not finished (so the car name or key can change). */
    suspend fun cancel() = withContext(Dispatchers.IO) {
        synchronized(this@Tunnel) {
            if (!_joined.value) {
                Tsbridge.stop()
                ports = emptyMap()
                host = null
            }
        }
    }

    /** https://<frigate tailnet address>:8971/... → https://127.0.0.1:<forward>/... */
    fun rewrite(url: String): String {
        val h = host ?: return url
        val u = url.toHttpUrlOrNull() ?: return url
        if (!u.host.equals(h, ignoreCase = true)) return url
        val local = ports[u.port] ?: return url
        return u.newBuilder().host(LOOPBACK).port(local).build().toString()
    }

    /** Host and port to use for a Frigate-server port, given the host Lookout is connected to. */
    fun via(connectedHost: String, port: Int): Pair<String, Int> =
        if (connectedHost == LOOPBACK) LOOPBACK to (ports[port] ?: port) else connectedHost to port
}
