// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import android.app.Activity
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.initialization.AdapterStatus
import dev.avinya.ads.internal.suspendSingleShot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal class AndroidAdDiagnostics(
    private val activityProvider: () -> Activity?
) : AdDiagnostics {
    private val snapshot = MutableStateFlow<DiagnosticsSnapshot?>(null)

    private data class DiagnosticsSnapshot(
        val sdkVersion: String?,
        val adapterStatuses: List<AdapterInitializationStatus>
    )

    /**
     * Reads GMA's version and adapter statuses. MUST be called on the main dispatcher. Called
     * once from [AndroidGoogleAdManager]'s native initialization, which runs on
     * `nativeInitializationScope` (`Dispatchers.Main.immediate`).
     */
    internal fun captureSnapshotOnMain() {
        snapshot.value = DiagnosticsSnapshot(
            sdkVersion = runCatching { MobileAds.getVersion().toString() }.getOrNull(),
            adapterStatuses = runCatching {
                MobileAds.getInitializationStatus()?.adapterStatusMap.orEmpty().map { (name, status) ->
                    AdapterInitializationStatus(
                        adapterName = name,
                        initialized = status.initializationState == AdapterStatus.State.READY,
                        latencyMillis = status.latency.toLong(),
                        description = status.description
                    )
                }
            }.getOrElse { emptyList() }
        )
    }

    override suspend fun openAdInspector(): Boolean = withContext(Dispatchers.Main.immediate) {
        val activity = activityProvider() ?: return@withContext false
        suspendSingleShot { continuation ->
            MobileAds.openAdInspector(activity) { error -> continuation.resume(error == null) }
        }
    }

    override suspend fun openDebugMenu(adUnitId: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val activity = activityProvider() ?: return@withContext false
            MobileAds.openDebugMenu(activity, adUnitId)
            true
        }

    override fun sdkVersion(): String? = snapshot.value?.sdkVersion

    override fun adapterStatuses(): List<AdapterInitializationStatus> =
        snapshot.value?.adapterStatuses ?: emptyList()
}
