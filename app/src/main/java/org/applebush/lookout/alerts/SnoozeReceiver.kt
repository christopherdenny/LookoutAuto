package org.applebush.lookout.alerts

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.applebush.lookout.LookoutApp
import org.applebush.lookout.data.AuthState
import org.applebush.lookout.data.prettyName

/** Handles the "Snooze" buttons on alert notifications. */
class SnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val camera = intent.getStringExtra(EXTRA_CAMERA)
        val minutes = intent.getIntExtra(EXTRA_MINUTES, 30)
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        val app = context.applicationContext as LookoutApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                withTimeoutOrNull(8_000) { app.repo.state.first { it !is AuthState.Loading } }
                val until = System.currentTimeMillis() + minutes * 60_000L
                val r = app.repo.rules.value.withoutExpiredSnoozes()
                app.repo.saveRules(
                    if (camera == null) r.copy(snoozeAllUntil = until)
                    else r.copy(snoozedCameras = r.snoozedCameras + (camera to until))
                )
                NotificationManagerCompat.from(app).cancel(notificationId)
                val what = camera?.prettyName() ?: "All alerts"
                val span = if (minutes >= 60) "${minutes / 60} h" else "$minutes min"
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "$what snoozed for $span", Toast.LENGTH_SHORT).show()
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_CAMERA = "snooze_camera"
        const val EXTRA_MINUTES = "snooze_minutes"
        const val EXTRA_NOTIFICATION_ID = "snooze_notification_id"
    }
}
