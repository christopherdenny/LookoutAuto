package org.applebush.lookout.alerts

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.applebush.lookout.LookoutApp
import org.applebush.lookout.data.AuthState
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.ReviewItem
import org.applebush.lookout.data.ReviewUpdate
import org.applebush.lookout.data.WsMessage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Keeps one WebSocket open to Frigate's /ws endpoint. Frigate pushes a "reviews" message the moment
 * an alert or detection starts or changes; matching ones become phone notifications.
 * After any disconnect it asks the REST API what it missed, so nothing slips through a gap.
 * When Frigate's generative AI writes a description, the notification is updated in place.
 */
class AlertService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repo: Repo
    private val wsClient: OkHttpClient by lazy {
        repo.http.newBuilder()
            .pingInterval(45, TimeUnit.SECONDS) // detects dead connections (Wi-Fi drop, server restart)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
    @Volatile private var socket: WebSocket? = null
    @Volatile private var lastFailure: String = "Can't reach Frigate"
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val mutex = Mutex()
    private val handled = LinkedHashSet<String>()
    private val lastByCamera = HashMap<String, Long>()

    /** Newest copy of each review, so a delayed decision sees the latest face/object info. */
    private val latest = ConcurrentHashMap<String, ReviewItem>()
    private val waitingForFace: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private class Posted(val review: ReviewItem, val picture: Bitmap?, @Volatile var description: String?)
    private val posted = object : LinkedHashMap<String, Posted>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Posted>?) = size > 20
    }
    private val eventToReview = ConcurrentHashMap<String, String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        repo = (application as LookoutApp).repo
        val n = Notifier.monitor(this, "Connecting…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(Notifier.MONITOR_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifier.MONITOR_ID, n)
        }
        registerNetworkCallback()
        scope.launch { run() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        socket?.close(1000, null)
        netCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        scope.cancel()
        _status.value = "Off"
        super.onDestroy()
    }

    private suspend fun run() {
        val st = repo.state.first { it !is AuthState.Loading }
        if (st !is AuthState.Ready || !repo.rules.value.enabled) { stopSelf(); return }
        scope.launch { repo.rules.first { !it.enabled }; stopSelf() }
        scope.launch { repo.state.first { it is AuthState.SignedOut }; stopSelf() }

        var backoff = 2_000L
        while (scope.isActive) {
            val done = CompletableDeferred<Boolean>()
            open(done)
            val wasOpen = done.await()
            backoff = if (wasOpen) 2_000L else (backoff * 2).coerceAtMost(300_000L)
            setStatus("$lastFailure — retrying")
            withTimeoutOrNull(backoff) { wake.receive() }
        }
    }

    private fun open(done: CompletableDeferred<Boolean>) {
        var opened = false
        val req = Request.Builder().url(repo.session.url("ws")).build()
        socket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                setStatus("Connected · watching for alerts")
                scope.launch { catchUp() }
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(opened) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                lastFailure = describe(t, response)
                done.complete(opened)
            }
        })
    }

    /** Frigate sometimes sends payloads as JSON, sometimes as a JSON-encoded string. */
    private fun payloadObject(p: JsonElement): JsonObject? = runCatching {
        if (p is JsonPrimitive && p.isString) repo.json.parseToJsonElement(p.content).jsonObject else p.jsonObject
    }.getOrNull()

    private fun handle(text: String) {
        val msg = runCatching { repo.json.decodeFromString(WsMessage.serializer(), text) }.getOrNull() ?: return
        val obj = msg.payload?.let(::payloadObject) ?: return
        when (msg.topic) {
            "reviews" -> onReview(obj)
            "tracked_object_update" -> onTrackedObjectUpdate(obj)
        }
    }

    private fun onReview(obj: JsonObject) {
        val update = runCatching { repo.json.decodeFromJsonElement(ReviewUpdate.serializer(), obj) }.getOrNull() ?: return
        val r = update.after ?: return
        latest[r.id] = r
        if (latest.size > 300) latest.keys.firstOrNull()?.let { latest.remove(it) }
        if (update.type != "new" && update.type != "update") return
        scope.launch {
            if (r.startTime > repo.lastAlertTs()) repo.setLastAlertTs(r.startTime)
            if (r.id in waitingForFace) return@launch // the pending check will use the newest copy
            if (repo.rules.value.needsFaceWait(r) && waitingForFace.add(r.id)) {
                delay(6_000) // give face recognition a moment to name the person
                waitingForFace.remove(r.id)
                val newest = latest[r.id] ?: r
                if (consider(newest)) post(newest)
                return@launch
            }
            if (consider(r)) post(r)
        }
    }

    /** Frigate's GenAI publishes object descriptions here when they're ready. */
    private fun onTrackedObjectUpdate(obj: JsonObject) {
        if ((obj["type"] as? JsonPrimitive)?.content != "description") return
        val eventId = (obj["id"] as? JsonPrimitive)?.content ?: return
        val desc = (obj["description"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return
        val reviewId = eventToReview[eventId] ?: return
        updateDescription(reviewId, desc)
    }

    private fun updateDescription(reviewId: String, desc: String) {
        val p = synchronized(posted) { posted[reviewId] } ?: return
        if (p.description == desc) return
        p.description = desc
        if (Notifier.isShowing(this, p.review)) Notifier.review(this, p.review, p.picture, desc)
    }

    /** True if this review should notify now. Each review notifies at most once. */
    private suspend fun consider(r: ReviewItem): Boolean = mutex.withLock {
        if (r.id in handled) return@withLock false
        val rules = repo.rules.value
        // Not matching yet? Leave it unhandled: a later update may add an object you care about.
        if (!rules.matches(r)) return@withLock false
        handled.add(r.id)
        if (handled.size > 500) handled.remove(handled.first())
        val now = System.currentTimeMillis()
        val last = lastByCamera[r.camera] ?: 0L
        if (rules.cooldownSeconds > 0 && now - last < rules.cooldownSeconds * 1000L) return@withLock false
        lastByCamera[r.camera] = now
        true
    }

    private suspend fun catchUp() {
        val nowSec = System.currentTimeMillis() / 1000.0
        val since = maxOf(repo.lastAlertTs(), nowSec - 3600) // never replay more than an hour
        val missed = runCatching {
            repo.reviews(severity = null, includeReviewed = false, after = since)
        }.getOrNull() ?: return
        val fresh = missed.sortedBy { it.startTime }.filter { consider(it) }
        if (fresh.size <= 3) fresh.forEach { post(it) }
        else Notifier.summary(this, fresh.size, fresh.map { it.camera })
        missed.maxOfOrNull { it.startTime }?.let { if (it > repo.lastAlertTs()) repo.setLastAlertTs(it) }
    }

    private suspend fun post(r: ReviewItem) {
        val urls = listOfNotNull(
            r.thumbPath.takeIf { it.isNotBlank() }?.let { repo.reviewThumbUrl(r) },
            repo.snapshotUrl(r.camera, 360),
        )
        val picture = urls.firstNotNullOfOrNull { url ->
            runCatching { repo.fetchBytes(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        }
        val desc = r.aiSummary
        synchronized(posted) { posted[r.id] = Posted(r, picture, desc) }
        r.data.detections.forEach { eventToReview[it] = r.id }
        Notifier.review(this, r, picture, desc)
        if (desc == null) scope.launch { pollForDescription(r) }
    }

    /**
     * Backup for the websocket: GenAI descriptions are written after the object leaves the frame,
     * so check a few times over the next ~2 minutes. Does nothing if GenAI isn't enabled in Frigate.
     */
    private suspend fun pollForDescription(r: ReviewItem) {
        for (wait in listOf(20_000L, 30_000L, 60_000L)) {
            delay(wait)
            val p = synchronized(posted) { posted[r.id] } ?: return
            if (p.description != null) return
            val fresh = repo.findReviewById(r.id) ?: r
            val desc = fresh.aiSummary
                ?: fresh.data.detections.firstNotNullOfOrNull { id ->
                    runCatching { repo.event(id).aiDescription }.getOrNull()
                }
            if (desc != null) { updateDescription(r.id, desc); return }
        }
    }

    /** Turns a connection failure into something actionable for the status notification. */
    private fun describe(t: Throwable, response: Response?): String = when {
        response?.code == 401 -> "Login expired · open Lookout and sign in"
        response != null -> "Frigate returned HTTP ${response.code}"
        t is javax.net.ssl.SSLPeerUnverifiedException ||
            t is javax.net.ssl.SSLHandshakeException ||
            t.cause is java.security.cert.CertificateException ->
            "Frigate's certificate changed · sign out and re-pin"
        t is java.net.UnknownHostException -> "Server name not found · not on home network?"
        t is java.net.ConnectException || t is java.net.SocketTimeoutException ||
            t is java.net.NoRouteToHostException -> "Frigate not reachable · not on home network?"
        else -> "Can't reach Frigate (${t.javaClass.simpleName})"
    }

    private fun setStatus(text: String) {
        _status.value = text
        Notifier.updateMonitor(this, text)
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { wake.trySend(Unit) } // retry now, skip the backoff
        }
        runCatching { cm.registerDefaultNetworkCallback(cb); netCallback = cb }
    }

    companion object {
        private val _status = MutableStateFlow("Off")
        val status: StateFlow<String> = _status.asStateFlow()

        fun start(ctx: Context) {
            runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, AlertService::class.java))
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AlertService::class.java))
        }
    }
}
