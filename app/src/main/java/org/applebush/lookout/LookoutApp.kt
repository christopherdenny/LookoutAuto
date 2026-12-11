package org.applebush.lookout

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.applebush.lookout.auto.Tunnel
import org.applebush.lookout.data.Repo

class LookoutApp : Application(), SingletonImageLoader.Factory {
    lateinit var repo: Repo
        private set

    override fun onCreate() {
        super.onCreate()
        // Car edition: no notifications. The embedded Tailscale tunnel starts first; Repo waits
        // for it (briefly) before reconnecting to Frigate.
        Tunnel.init(this)
        repo = Repo(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { Tunnel.launch(this@LookoutApp) }
    }

    /** Coil shares the app's OkHttp client, so thumbnails get the same auth + TLS pinning. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { repo.http })) }
            .crossfade(true)
            .build()
}
