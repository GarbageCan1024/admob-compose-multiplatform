// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.Process

/** Conservative preflight. GMA still makes the final decision at show time. */
internal fun isForegroundForFullScreenAd(
    interactive: Boolean,
    keyguardLocked: Boolean,
    importance: Int?,
): Boolean = interactive &&
    !keyguardLocked &&
    importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

/** Defer to GMA if system services are unavailable. */
internal fun Context.isForegroundForFullScreenAd(): Boolean {
    val keyguard = getSystemService(KeyguardManager::class.java) ?: return true
    val power = getSystemService(PowerManager::class.java) ?: return true
    val activityManager = getSystemService(ActivityManager::class.java) ?: return true
    val processes = activityManager.runningAppProcesses ?: return true
    val importance = processes.firstOrNull { it.pid == Process.myPid() }?.importance
    return isForegroundForFullScreenAd(power.isInteractive, keyguard.isKeyguardLocked, importance)
}
