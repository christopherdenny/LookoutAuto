package org.applebush.lookout.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.applebush.lookout.LookoutApp
import org.applebush.lookout.data.AuthState
import org.applebush.lookout.isTv

/** Restarts alert monitoring after a reboot or an app update, if alerts are turned on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (isTv(context)) return // alerts are phone-only
        val pending = goAsync()
        val app = context.applicationContext as LookoutApp
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val st = withTimeoutOrNull(8_000) { app.repo.state.first { it !is AuthState.Loading } }
                if (st is AuthState.Ready && app.repo.rules.value.enabled) AlertService.start(app)
            } finally {
                pending.finish()
            }
        }
    }
}
