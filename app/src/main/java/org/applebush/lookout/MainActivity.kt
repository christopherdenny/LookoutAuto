package org.applebush.lookout

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.applebush.lookout.alerts.AlertService
import org.applebush.lookout.alerts.Notifier
import org.applebush.lookout.auto.CAR_APP
import org.applebush.lookout.data.AuthState
import org.applebush.lookout.data.PendingReview
import org.applebush.lookout.ui.AppRoot
import org.applebush.lookout.ui.LookoutTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repo = (application as LookoutApp).repo
        handleNotificationTap(intent)
        lifecycleScope.launch {
            val st = repo.state.first { it !is AuthState.Loading }
            // Alerts are phone-only; the TV and car builds just show cameras.
            if (!CAR_APP && !isTv(this@MainActivity) && st is AuthState.Ready && repo.rules.value.enabled) AlertService.start(this@MainActivity)
        }
        setContent { LookoutTheme { AppRoot(repo) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationTap(intent)
    }

    private fun handleNotificationTap(intent: Intent?) {
        val id = intent?.getStringExtra(Notifier.EXTRA_REVIEW_ID) ?: return
        val pending = PendingReview(
            id = id,
            camera = intent.getStringExtra(Notifier.EXTRA_CAMERA),
            start = intent.getDoubleExtra(Notifier.EXTRA_START, 0.0),
        )
        intent.removeExtra(Notifier.EXTRA_REVIEW_ID)
        (application as LookoutApp).repo.pendingReview.value = pending
    }
}
