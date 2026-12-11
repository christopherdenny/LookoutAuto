package org.applebush.lookout

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * True on Android TV devices such as the Nvidia Shield. The TV build is view-only:
 * no alert service, a remote-friendly camera wall, and D-pad controls in fullscreen.
 */
fun isTv(ctx: Context): Boolean {
    val ui = ctx.getSystemService(UiModeManager::class.java)
    return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}
