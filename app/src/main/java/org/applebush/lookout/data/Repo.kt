package org.applebush.lookout.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.applebush.lookout.alerts.AlertRules
import org.applebush.lookout.auto.Tunnel
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

sealed interface AuthState {
    data object Loading : AuthState
    data class SignedOut(val prefill: SettingsStore.Saved, val message: String? = null) : AuthState
    data class Ready(val baseUrl: String, val authenticated: Boolean) : AuthState
}

class Repo(context: Context) {
    val session = Session()
    val http: OkHttpClient = Http.build(session)
    private val store = SettingsStore(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

    @Volatile private var api: FrigateApi? = null
    private fun api() = api ?: error("Not connected")

    private val _state = MutableStateFlow<AuthState>(AuthState.Loading)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    private val _rules = MutableStateFlow(AlertRules())
    val rules: StateFlow<AlertRules> = _rules.asStateFlow()

    private val _live = MutableStateFlow(LiveSettings())
    val live: StateFlow<LiveSettings> = _live.asStateFlow()

    suspend fun saveLive(l: LiveSettings) {
        _live.value = l
        store.putString("rtsp_enabled", l.enabled.toString())
        store.putString("rtsp_port", l.port.toString())
        store.putString("rtsp_user", l.user)
        store.putSecret("rtsp_pass", l.pass)
        store.putString("reo_port", l.reoPort.toString())
        store.putSecret("reo_pass", l.reoPass)
        reoCookie = null
    }

    // ---- reostream (battery cameras) --------------------------------------------------
    // reostream's RTSP and streaming ports deliberately never wake a battery camera, so a
    // recorder can't drain it. Its signed-in control page (port 8562) can: Lookout signs in
    // like a browser and plays the camera's sub stream as MPEG-TS from there. reostream stops
    // the stream 10 s after Lookout disconnects, or after 5 minutes regardless.

    /** Plain client for reostream: no Frigate token, long read timeout to sit through a wake. */
    val reoHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    @Volatile private var reoCookie: Pair<String, Long>? = null
    @Volatile private var go2rtcSources: Map<String, String> = emptyMap()

    val reostreamConfigured get() = live.value.reoPass.isNotBlank()

    /** reostream's name for a go2rtc stream: read from its rtsp://...:8561/<Name> source. */
    fun reostreamName(camera: String): String {
        go2rtcSources[camera]?.let { src ->
            Regex(""":8561/([^/?#]+)""").find(src)?.groupValues?.get(1)?.let { return it.removeSuffix("_sub") }
        }
        // Fallback: fence_camera -> Fence
        return camera.removeSuffix("_camera").replaceFirstChar { it.uppercase() }
    }

    private fun reoBase(): String {
        val (host, port) = Tunnel.via(session.baseUrl?.host ?: error("Not connected"), live.value.reoPort)
        return "http://$host:$port"
    }

    /** Signs in to reostream's control page (session cookie, cached for an hour). */
    private suspend fun reoLogin(): String = withContext(Dispatchers.IO) {
        reoCookie?.takeIf { System.currentTimeMillis() - it.second < 3_600_000 }?.let { return@withContext it.first }
        val body = okhttp3.FormBody.Builder().add("password", live.value.reoPass).build()
        val req = Request.Builder().url("${reoBase()}/login").post(body).build()
        reoHttp.newCall(req).execute().use { r ->
            if (r.code == 401) error("reostream password rejected")
            val cookie = r.headers("Set-Cookie")
                .map { it.substringBefore(';') }
                .firstOrNull { it.startsWith("reostream_control_session=") }
                ?: error("reostream sign-in failed (HTTP ${r.code})")
            reoCookie = cookie to System.currentTimeMillis()
            cookie
        }
    }

    /** URL and cookie for a battery camera's live sub stream through reostream. */
    suspend fun reostreamLive(camera: String): Pair<String, String> {
        val cookie = reoLogin()
        val name = android.net.Uri.encode(reostreamName(camera) + "_sub")
        return "${reoBase()}/stream/$name.ts" to cookie
    }

    fun forgetReostreamSession() { reoCookie = null }

    /** go2rtc restream URL for a camera, on the same host as the Frigate server. */
    fun rtspUrl(camera: String): String {
        val l = live.value
        val (host, port) = Tunnel.via(session.baseUrl?.host ?: error("Not connected"), l.port)
        val auth = if (l.user.isNotBlank()) "${android.net.Uri.encode(l.user)}:${android.net.Uri.encode(l.pass)}@" else ""
        return "rtsp://$auth$host:$port/${android.net.Uri.encode(camera)}"
    }

    suspend fun event(id: String) = api().event(id)

    suspend fun findReviewById(id: String): ReviewItem? = runCatching { review(id) }.getOrNull()

    /** Downloads a clip to [dest] using the authenticated, pinned client. */
    suspend fun downloadTo(url: String, dest: java.io.File) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) error("Frigate returned HTTP ${r.code}")
            dest.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
        }
    }

    private val linksSerializer = kotlinx.serialization.builtins.MapSerializer(
        kotlinx.serialization.serializer<String>(),
        kotlinx.serialization.builtins.SetSerializer(kotlinx.serialization.serializer<String>()),
    )
    private val _neighbors = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /** Which cameras can see the same moving object. Empty = treat all cameras as linked. */
    val neighbors: StateFlow<Map<String, Set<String>>> = _neighbors.asStateFlow()

    suspend fun saveNeighbors(map: Map<String, Set<String>>) {
        _neighbors.value = map
        store.putString("camera_links", json.encodeToString(linksSerializer, map))
    }

    /** Cameras screen layout (one column vs. grid), remembered across launches. */
    private val _gridLayout = MutableStateFlow(false)
    val gridLayout: StateFlow<Boolean> = _gridLayout.asStateFlow()

    suspend fun setGridLayout(grid: Boolean) {
        _gridLayout.value = grid
        store.putString("grid_layout", grid.toString())
    }

    /** Review id from a tapped notification, waiting for the UI to open it. */
    val pendingReview = MutableStateFlow<PendingReview?>(null)

    /** Finds a review by id; falls back to searching that camera's recent list. */
    suspend fun findReview(p: PendingReview): ReviewItem? =
        runCatching { review(p.id) }.getOrNull()
            ?: runCatching {
                reviews(severity = null, includeReviewed = true, camera = p.camera, after = p.start - 5)
                    .firstOrNull { it.id == p.id }
            }.getOrNull()

    fun clipUrl(camera: String, start: Double, end: Double) =
        session.url("api/$camera/start/${start.toLong()}/end/${end.toLong()}/clip.mp4")

    /** Epoch seconds of the last time the user dismissed "While you were away". */
    @Volatile var lastSeen: Double = 0.0
        private set

    init {
        session.onTokenRefreshed = { t -> scope.launch { store.saveToken(t) } }
        session.onUnauthorized = { scope.launch { signOut(expired = true) } }
        scope.launch { restore() }
    }

    private suspend fun restore() {
        Tunnel.awaitLaunch() // car: the saved Frigate address is reached through the tunnel
        val s = store.load()
        lastSeen = s.lastSeen
        _rules.value = store.getString("alert_rules")
            ?.let { runCatching { json.decodeFromString(AlertRules.serializer(), it) }.getOrNull() }
            ?: AlertRules()
        _gridLayout.value = store.getString("grid_layout") == "true"
        _reolinkShortcuts.value = store.getString("reolink_shortcuts")
            ?.let { runCatching { json.decodeFromString(shortcutSerializer, it) }.getOrNull() }
            ?: DEFAULT_SHORTCUTS
        _poweredViewOnly.value = store.getString("powered_view_only")
            ?.let { runCatching { json.decodeFromString(hiddenSerializer, it) }.getOrNull() }
            .orEmpty()
        _hiddenViewOnly.value = store.getString("hidden_view_only")
            ?.let { runCatching { json.decodeFromString(hiddenSerializer, it) }.getOrNull() }
            .orEmpty()
        _neighbors.value = store.getString("camera_links")
            ?.let { runCatching { json.decodeFromString(linksSerializer, it) }.getOrNull() }
            .orEmpty()
        _live.value = LiveSettings(
            enabled = store.getString("rtsp_enabled") != "false",
            port = store.getString("rtsp_port")?.toIntOrNull() ?: 8554,
            user = store.getString("rtsp_user").orEmpty(),
            pass = store.getSecret("rtsp_pass").orEmpty(),
            reoPort = store.getString("reo_port")?.toIntOrNull() ?: 8562,
            reoPass = store.getSecret("reo_pass").orEmpty(),
        )
        val url = s.baseUrl
        if (url != null && (s.mode == "open" || (s.mode == "auth" && s.token != null))) {
            connect(url, s.token, s.cfClientId, s.cfClientSecret, s.certPin)
            _state.value = AuthState.Ready(url, authenticated = s.mode == "auth")
        } else {
            _state.value = AuthState.SignedOut(s)
        }
    }

    private fun connect(url: String, token: String?, cfId: String?, cfSecret: String?, pin: String?) {
        // Car: Frigate's tailnet address → its 127.0.0.1 forward through the embedded Tailscale node.
        val base = Tunnel.rewrite(url.trimEnd('/')).trimEnd('/') + "/"
        session.baseUrl = base.toHttpUrl()
        session.token = token
        session.cfClientId = cfId
        session.cfClientSecret = cfSecret
        session.certPinSha256 = pin
        api = Retrofit.Builder()
            .baseUrl(base)
            .client(http)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(FrigateApi::class.java)
    }

    /** Blank username = unauthenticated mode (port 5000, LAN only). */
    suspend fun signIn(
        url: String, user: String, password: String,
        cfId: String?, cfSecret: String?, pin: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeUrl(url)
            connect(clean, null, cfId, cfSecret, pin)
            val authed = user.isNotBlank()
            if (authed) {
                val body = json.encodeToString(LoginBody.serializer(), LoginBody(user, password))
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url(session.url("api/login")).post(body).build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) error(
                        when (r.code) {
                            401 -> "Wrong username or password"
                            429 -> "Too many failed logins — wait a minute and retry"
                            403 -> "Blocked (Cloudflare Access?) — check the service token"
                            else -> "Login failed (HTTP ${r.code})"
                        }
                    )
                    session.token = Cookies.findToken(r.headers("Set-Cookie"))
                        ?: error("Login succeeded but no token came back. Are you on port 8971?")
                }
            }
            api().stats() // proves URL, TLS, and auth all work
            store.saveConnection(clean, if (authed) "auth" else "open", session.token, cfId, cfSecret, pin)
            _state.value = AuthState.Ready(clean, authenticated = authed)
        }.onFailure {
            session.token = null
        }
    }

    suspend fun signOut(expired: Boolean = false) {
        session.token = null
        api = null
        store.clearAuth()
        _state.value = AuthState.SignedOut(
            store.load(),
            if (expired) "Your session expired. Sign in again." else null,
        )
    }

    fun probeCertificate(url: String): Result<String> =
        runCatching { CertUtil.probeFingerprint(Tunnel.rewrite(normalizeUrl(url))) }

    // ---- data ---------------------------------------------------------------

    suspend fun stats() = api().stats()

    suspend fun reviews(severity: String?, includeReviewed: Boolean, camera: String? = null, after: Double? = null) =
        api().reviews(
            severity = severity,
            reviewed = if (includeReviewed) 1 else 0,
            cameras = camera ?: "all",
            after = after,
        )

    suspend fun markReviewed(ids: List<String>) {
        if (ids.isNotEmpty()) api().markReviewed(ReviewedBody(ids))
    }

    suspend fun events(camera: String? = null, label: String? = null) =
        api().events(cameras = camera ?: "all", labels = label ?: "all")

    suspend fun review(id: String) = api().review(id)

    suspend fun saveRules(r: AlertRules) {
        _rules.value = r
        store.putString("alert_rules", json.encodeToString(AlertRules.serializer(), r))
    }

    suspend fun lastAlertTs(): Double = store.getDouble("last_alert_ts") ?: 0.0
    suspend fun setLastAlertTs(ts: Double) = store.putDouble("last_alert_ts", ts)

    suspend fun setLastSeen(ts: Double) {
        lastSeen = ts
        store.setLastSeen(ts)
    }

    suspend fun fetchBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            r.body!!.bytes()
        }
    }

    // ---- URLs (all same-origin, so the client attaches auth automatically) ----

    fun snapshotUrl(camera: String, height: Int) =
        if (camera in viewOnlyNames) session.url("api/go2rtc/frame.jpeg?src=${android.net.Uri.encode(camera)}&t=${System.currentTimeMillis()}")
        else session.url("api/$camera/latest.jpg?h=$height&t=${System.currentTimeMillis()}")

    /** Restream-only cameras (in go2rtc but not Frigate): live view only, no detection/alerts. */
    @Volatile var viewOnlyNames: Set<String> = emptySet()
        private set

    suspend fun viewOnlyCameras(frigateCameras: Set<String>): List<String> {
        val all = runCatching { api().go2rtcStreams() }.getOrDefault(emptyMap())
        go2rtcSources = all.mapValues { (_, v) ->
            runCatching {
                v.jsonObject["producers"]?.jsonArray?.joinToString(" ") {
                    it.jsonObject["url"]?.jsonPrimitive?.content.orEmpty()
                }.orEmpty()
            }.getOrDefault("")
        }
        val streams = all.keys
        val frigateLower = frigateCameras.map { it.lowercase() }.toSet()
        val hidden = hiddenViewOnly.value
        // Skip Frigate cameras and their common sub-stream names.
        val list = streams.filter { s ->
            val l = s.lowercase()
            l !in frigateLower && frigateLower.none { l == "${it}_sub" || l == "${it}_main" } && s !in hidden
        }.sorted()
        viewOnlyNames = list.toSet()
        return list
    }

    suspend fun allRestreams(frigateCameras: Set<String>): List<String> {
        val streams = runCatching { api().go2rtcStreams().keys }.getOrDefault(emptySet())
        val frigateLower = frigateCameras.map { it.lowercase() }.toSet()
        return streams.filter { it.lowercase() !in frigateLower }.sorted()
    }

    /** Battery/solar cameras shown as tiles that open the Reolink app. */
    private val shortcutSerializer = kotlinx.serialization.builtins.ListSerializer(kotlinx.serialization.serializer<String>())
    private val _reolinkShortcuts = MutableStateFlow(DEFAULT_SHORTCUTS)
    val reolinkShortcuts: StateFlow<List<String>> = _reolinkShortcuts.asStateFlow()

    suspend fun saveReolinkShortcuts(names: List<String>) {
        _reolinkShortcuts.value = names
        store.putString("reolink_shortcuts", json.encodeToString(shortcutSerializer, names))
    }

    /** View-only cameras the user marked as always-powered. Every other view-only camera is treated
     *  as battery-powered: no background snapshots, it only connects when opened. */
    private val _poweredViewOnly = MutableStateFlow<Set<String>>(emptySet())
    val poweredViewOnly: StateFlow<Set<String>> = _poweredViewOnly.asStateFlow()

    fun isBatteryCamera(name: String) = name in viewOnlyNames && name !in _poweredViewOnly.value

    suspend fun setViewOnlyPowered(name: String, powered: Boolean) {
        val next = if (powered) _poweredViewOnly.value + name else _poweredViewOnly.value - name
        _poweredViewOnly.value = next
        store.putString("powered_view_only", json.encodeToString(hiddenSerializer, next))
    }

    private val hiddenSerializer = kotlinx.serialization.builtins.SetSerializer(kotlinx.serialization.serializer<String>())
    private val _hiddenViewOnly = MutableStateFlow<Set<String>>(emptySet())
    val hiddenViewOnly: StateFlow<Set<String>> = _hiddenViewOnly.asStateFlow()

    suspend fun setViewOnlyHidden(name: String, hidden: Boolean) {
        val next = if (hidden) _hiddenViewOnly.value + name else _hiddenViewOnly.value - name
        _hiddenViewOnly.value = next
        store.putString("hidden_view_only", json.encodeToString(hiddenSerializer, next))
    }

    fun reviewThumbUrl(r: ReviewItem) =
        session.url(r.thumbPath.removePrefix("/media/frigate/"))

    fun eventThumbUrl(id: String) = session.url("api/events/$id/thumbnail.jpg")

    fun eventClipUrl(id: String) = session.url("api/events/$id/clip.mp4")

    /** Recording clip covering the whole review window, with a little padding. */
    fun reviewClipUrl(r: ReviewItem): String {
        val start = (r.startTime - 3).toLong()
        val end = ((r.endTime ?: (r.startTime + 60)) + 3).toLong()
        return session.url("api/${r.camera}/start/$start/end/$end/clip.mp4")
    }

    companion object {
        val DEFAULT_SHORTCUTS = listOf("Street Camera", "Fence Camera", "Shed Camera", "Creek Camera")

        fun normalizeUrl(input: String): String {
            val t = input.trim().trimEnd('/')
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        }
    }
}

data class PendingReview(val id: String, val camera: String?, val start: Double)

data class LiveSettings(
    val enabled: Boolean = true,
    val port: Int = 8554,
    val user: String = "",
    val pass: String = "",
    /** reostream control page port and password, used to wake battery cameras. */
    val reoPort: Int = 8562,
    val reoPass: String = "",
)
