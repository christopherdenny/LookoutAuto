package org.applebush.lookout.data

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/** Live connection settings, read by the shared OkHttp client on every request. */
class Session {
    @Volatile var baseUrl: HttpUrl? = null
    @Volatile var token: String? = null
    @Volatile var cfClientId: String? = null
    @Volatile var cfClientSecret: String? = null
    @Volatile var certPinSha256: String? = null
    @Volatile var onTokenRefreshed: (String) -> Unit = {}
    @Volatile var onUnauthorized: () -> Unit = {}

    fun url(path: String): String =
        baseUrl.toString().trimEnd('/') + "/" + path.trimStart('/')

    fun isSameOrigin(url: HttpUrl): Boolean {
        val b = baseUrl ?: return false
        return url.scheme == b.scheme && url.host == b.host && url.port == b.port
    }
}

object Http {
    fun build(session: Session): OkHttpClient {
        val tm = PinningTrustManager(session)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        val defaultHv = HttpsURLConnection.getDefaultHostnameVerifier()
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, tm)
            // A pinned leaf cert is trusted even if its name doesn't match (Frigate's
            // self-signed cert won't match a LAN IP). Otherwise normal hostname checks apply.
            .hostnameVerifier { host, s -> defaultHv.verify(host, s) || CertUtil.leafMatches(s, session.certPinSha256) }
            .followSslRedirects(false) // never follow an https → http redirect with your token attached
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(AuthInterceptor(session))
            .build()
    }
}

/**
 * Adds the bearer token and optional Cloudflare Access service-token headers — but only to
 * requests for the configured Frigate origin, so credentials never leak to other hosts.
 * Picks up refreshed JWTs from Set-Cookie and reports expired sessions.
 */
private class AuthInterceptor(private val s: Session) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val same = s.isSameOrigin(req.url)
        val builder = req.newBuilder()
        if (same) {
            s.token?.let { builder.header("Authorization", "Bearer $it") }
            s.cfClientId?.takeIf { it.isNotBlank() }?.let { builder.header("CF-Access-Client-Id", it) }
            s.cfClientSecret?.takeIf { it.isNotBlank() }?.let { builder.header("CF-Access-Client-Secret", it) }
        }
        val res = chain.proceed(builder.build())
        if (same) {
            Cookies.findToken(res.headers("Set-Cookie"))?.let { fresh ->
                if (s.token != null && fresh != s.token) {
                    s.token = fresh
                    s.onTokenRefreshed(fresh)
                }
            }
            if (res.code == 401 && s.token != null && !req.url.encodedPath.endsWith("/login")) {
                s.onUnauthorized()
            }
        }
        return res
    }
}

object Cookies {
    /** Frigate's JWT cookie is "frigate_token" by default (configurable via auth.cookie_name). */
    fun findToken(setCookies: List<String>): String? = setCookies.firstNotNullOfOrNull { header ->
        val pair = header.substringBefore(';')
        val name = pair.substringBefore('=').trim()
        val value = pair.substringAfter('=', "").trim()
        value.takeIf { name.contains("token", ignoreCase = true) && it.isNotEmpty() }
    }
}

/**
 * System trust first; if that fails, accept only a leaf certificate matching the user's pin.
 * Extends X509ExtendedTrustManager and forwards the socket/engine, because Android requires
 * hostname-aware checks whenever network_security_config.xml has a <domain-config>.
 */
private class PinningTrustManager(private val s: Session) : X509ExtendedTrustManager() {
    private val system: X509ExtendedTrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()

    private inline fun orPinned(chain: Array<X509Certificate>, check: () -> Unit) {
        try {
            check()
        } catch (e: CertificateException) {
            if (chain.isEmpty() || !CertUtil.matches(chain[0], s.certPinSha256)) throw e
        }
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
        orPinned(chain) { system.checkServerTrusted(chain, authType, socket) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
        orPinned(chain) { system.checkServerTrusted(chain, authType, engine) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        orPinned(chain) { system.checkServerTrusted(chain, authType) }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
        system.checkClientTrusted(chain, authType, socket)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
        system.checkClientTrusted(chain, authType, engine)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
}

object CertUtil {
    fun sha256(cert: Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    private fun normalize(p: String) = p.replace(":", "").replace(" ", "").uppercase()

    fun matches(cert: Certificate, pin: String?): Boolean =
        !pin.isNullOrBlank() && normalize(sha256(cert)) == normalize(pin)

    fun leafMatches(session: SSLSession, pin: String?): Boolean =
        runCatching { matches(session.peerCertificates[0], pin) }.getOrDefault(false)

    /**
     * Trust-on-first-use helper: connects WITHOUT validating the certificate and WITHOUT any
     * credentials, purely to read the server's leaf-cert fingerprint for the user to confirm.
     */
    fun probeFingerprint(url: String): String {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        // Talk TLS directly to host:port and read the certificate from the handshake. No HTTP
        // request is sent, so redirects (e.g. Frigate's login redirect) can't get in the way.
        val u = url.toHttpUrl()
        require(u.isHttps) { "Use an https:// URL to fetch a fingerprint" }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
        val raw = Socket()
        raw.connect(InetSocketAddress(u.host, u.port), 8_000)
        raw.soTimeout = 8_000
        (ssl.socketFactory.createSocket(raw, u.host, u.port, true) as SSLSocket).use { s ->
            s.startHandshake()
            return sha256(s.session.peerCertificates.first())
        }
    }
}
