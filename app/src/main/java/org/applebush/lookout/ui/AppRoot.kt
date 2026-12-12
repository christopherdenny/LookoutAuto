package org.applebush.lookout.ui

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import org.applebush.lookout.data.AuthState
import org.applebush.lookout.data.Repo
import org.applebush.lookout.data.prettyName
import org.applebush.lookout.isTv
import org.applebush.lookout.auto.CAR_APP
import org.applebush.lookout.auto.CarSetupScreen
import org.applebush.lookout.auto.CAR_EDGE_INSET
import org.applebush.lookout.auto.Tunnel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("cameras", "Cameras", Icons.Outlined.Videocam),
    Tab("events", "Events", Icons.Outlined.History),
    Tab("reviews", "Reviews", Icons.Outlined.DoneAll),
    Tab("status", "Status", Icons.Outlined.MonitorHeart),
)

@Composable
fun AppRoot(repo: Repo) {
    val state by repo.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val tv = remember { isTv(ctx) }
    val carJoined by Tunnel.joined.collectAsStateWithLifecycle()
    val content = @Composable {
        if (CAR_APP && !carJoined) CarSetupScreen()
        else when (val s = state) {
            AuthState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            is AuthState.SignedOut -> LoginScreen(repo, s)
            is AuthState.Ready -> MainNav(repo, s, tv)
        }
    }
    if (tv) TvFocusLook(content) else content()
}

@Composable
private fun MainNav(repo: Repo, ready: AuthState.Ready, tv: Boolean) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route
    val showBar = tabs.any { it.route == current }

    // Car: when the car shows its driving lock (or the screen goes off) this activity stops.
    // Drop the screens then, so no video keeps playing or downloading behind the lock.
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = !CAR_APP || lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    fun switchTab(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    val openClip: (String, String) -> Unit = { url, title ->
        nav.navigate("clip?url=${Uri.encode(url)}&title=${Uri.encode(title)}")
    }
    val openSettings = { nav.navigate("settings") }
    val openIncident: (String) -> Unit = { id -> nav.navigate("incident/${Uri.encode(id)}") }
    val openAlerts = { nav.navigate("alerts") }

    // A tapped notification lands here: look up the review and play its recording.
    val pending by repo.pendingReview.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        val p = pending ?: return@LaunchedEffect
        repo.pendingReview.value = null
        val r = repo.findReview(p)
        when {
            r != null -> {
                runCatching { repo.markReviewed(listOf(r.id)) }
                openIncident(r.id)
            }
            p.camera != null && p.start > 0 ->
                openClip(repo.clipUrl(p.camera, p.start - 3, p.start + 60), "${p.camera.prettyName()} · ${epochToTime(p.start)}")
            else -> switchTab("reviews")
        }
    }

    val host = @Composable { modifier: Modifier ->
        NavHost(nav, startDestination = "cameras", modifier = modifier) {
            composable("cameras") {
                if (tv) TvCamerasScreen(
                    repo, ready.baseUrl,
                    onOpenCamera = { nav.navigate("fullscreen/${Uri.encode(it)}") },
                    onOpenReviews = { switchTab("reviews") },
                    onSettings = openSettings,
                )
                else CamerasScreen(
                    repo, ready.baseUrl,
                    onOpenCamera = { nav.navigate("fullscreen/${Uri.encode(it)}") },
                    onOpenReviews = { switchTab("reviews") },
                    onSettings = openSettings,
                    onAlerts = openAlerts,
                )
            }
            composable("events") { EventsScreen(repo, openClip) }
            composable("reviews") { ReviewsScreen(repo, openIncident) }
            composable("incident/{id}") { e ->
                IncidentScreen(repo, e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
            }
            composable("status") { StatusScreen(repo, ready.baseUrl, openSettings) }
            composable("settings") {
                SettingsScreen(repo, ready.baseUrl, ready.authenticated, onBack = { nav.popBackStack() }, onAlerts = openAlerts)
            }
            composable("alerts") {
                if (tv) TvAlertsInfo(onBack = { nav.popBackStack() })
                else AlertsScreen(repo, onBack = { nav.popBackStack() })
            }
            composable("live/{camera}") { e ->
                val cam = e.arguments?.getString("camera").orEmpty()
                LiveScreen(
                    repo, cam,
                    onBack = { nav.popBackStack() },
                    onFullscreen = { nav.navigate("fullscreen/${Uri.encode(cam)}") },
                    onOpenClip = openClip,
                )
            }
            composable("fullscreen/{camera}") { e ->
                val onOpenActivity: (String) -> Unit = { cam ->
                    nav.navigate("live/${Uri.encode(cam)}") {
                        popUpTo("fullscreen/{camera}") { inclusive = true }
                    }
                }
                val cam = e.arguments?.getString("camera").orEmpty()
                if (tv) TvFullscreenScreen(repo, cam, onBack = { nav.popBackStack() }, onOpenActivity = onOpenActivity)
                else FullscreenCameraScreen(repo, cam, onBack = { nav.popBackStack() }, onOpenActivity = onOpenActivity)
            }
            composable("clip?url={url}&title={title}") { e ->
                ClipScreen(
                    repo,
                    url = e.arguments?.getString("url").orEmpty(),
                    title = e.arguments?.getString("title").orEmpty(),
                    onBack = { nav.popBackStack() },
                )
            }
        }
    }

    if (tv || CAR_APP) {
        // TV: tabs on a rail at the left, so the remote moves left into them from any screen.
        // Car: the same rail suits the wide landscape screen and keeps the tabs near the driver.
        Row(Modifier.fillMaxSize()) {
            if (showBar) NavigationRail(Modifier.fillMaxHeight()) {
                Spacer(Modifier.weight(1f))
                tabs.forEach { t ->
                    NavigationRailItem(
                        selected = current == t.route,
                        onClick = { switchTab(t.route) },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
                Spacer(Modifier.weight(1f))
            }
            // Car: keep content off the curved right edge of the screen (it hid the top-bar buttons).
            val edge = if (CAR_APP) Modifier.padding(end = CAR_EDGE_INSET) else Modifier
            if (visible) host(Modifier.weight(1f).fillMaxHeight().then(edge)) else Spacer(Modifier.weight(1f).fillMaxHeight())
        }
    } else Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBar) NavigationBar {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = current == t.route,
                        onClick = { switchTab(t.route) },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        host(Modifier.padding(pad).consumeWindowInsets(pad))
    }
}
