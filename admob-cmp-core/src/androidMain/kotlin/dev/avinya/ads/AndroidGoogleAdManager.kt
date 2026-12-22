// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import dev.avinya.ads.internal.DeclaredAppId
import dev.avinya.ads.internal.InitializationTimeouts
import dev.avinya.ads.internal.NativeAdManagerImpl
import dev.avinya.ads.internal.awaitNativeCallback
import dev.avinya.ads.internal.emitOrLogDrop
import dev.avinya.ads.nativead.AndroidNativeAdPlatform
import dev.avinya.ads.nativead.AndroidNativeMemorySignal
import dev.avinya.ads.nativead.NativeAdManager
import dev.avinya.ads.nativead.NativeAdMemoryPolicy
import com.google.android.gms.ads.MobileAds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

internal class AndroidGoogleAdManager(
    val appContext: Context,
    val activityProvider: () -> Activity?
) : GoogleAdManagerBase() {
    override val platformTag: String = "Android"
    override val nativeInitializationDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate

    /**
     * Shared by every full-screen slot, so a dismissed ad reverts audio to the global state this
     * manager actually applied to GMA rather than to hardcoded defaults.
     *
     * The supplier is deliberately lazy: slots are created before `initialize()` completes, and
     * `null` correctly means "the host configured nothing, so GMA's own defaults apply". iOS has
     * no equivalent — its slots take no audio controller at all.
     */
    private val fullScreenAudioController =
        AndroidFullScreenAudioController { appliedConfigIdentitySnapshot()?.globalRequestConfiguration }

    override val consent: ConsentController =
        AndroidConsentController(
            activityProvider,
            appContext,
            onCanRequestAds = resume@{ config ->
                val mode = privacyOptionsResumeMode() ?: return@resume
                initialize(config, mode)
            },
            storedConsentStart = storedConsentStart,
        )
    private val androidDiagnostics = AndroidAdDiagnostics(activityProvider)
    override val diagnostics: AdDiagnostics = androidDiagnostics
    override val tracking: AdTrackingController = AndroidTrackingController

    private val nativeManager = NativeAdManagerImpl(
        policy = null,
        platform = AndroidNativeAdPlatform(appContext),
        canRequestAds = { adRequestBlockedError() == null },
        // Routed through the shared drop-aware helper like every other emitter. This path called
        // tryEmit and discarded the Boolean -- the exact pattern emitOrLogDrop was introduced to
        // remove -- so a dropped native event was silent, precisely where batching makes bursts
        // most likely.
        eventSink = { mutableEvents.emitOrLogDrop(it, "NativeAds") },
    )
    override val nativeAds: NativeAdManager = nativeManager

    init {
        // Must run after `consent` above is constructed — see GoogleAdManagerBase.startAdmissionTracking.
        startAdmissionTracking()
    }

    /**
     * Registered once, when native ads are first configured — not in the constructor.
     *
     * Before this existed, `AndroidNativeMemorySignal` was built and unit-tested but never
     * constructed outside tests, so the memory-pressure trimming the documentation promises
     * simply did not happen. Registration is deferred to configuration time because there is
     * no inventory to trim until a coordinator exists, and because the manager is constructed
     * with a context that may not yet have an application attached.
     */
    private var memorySignal: AndroidNativeMemorySignal? = null

    internal override fun configureNativeAdsAfterAcceptedInitialization(config: AdConfig) {
        nativeManager.configure(config.nativeAdMemoryPolicy)
        if (memorySignal == null) {
            // `applicationContext` is null on a bare mock in host tests; fall back to the
            // context itself rather than failing initialization over a diagnostics listener.
            memorySignal = runCatching {
                AndroidNativeMemorySignal(appContext) { nativeManager.onMemoryPressure(it) }
            }.getOrElse { failure ->
                AdLogger.w(
                    "Could not observe Android memory pressure; native ad inventory will not be " +
                        "trimmed when the system asks for memory.",
                    failure,
                )
                null
            }
        }
    }

    override fun configuredNativePolicyOrNull(): NativeAdMemoryPolicy? = nativeManager.configuredPolicyOrNull()

    override fun onNativeConsentRevoked() {
        nativeManager.onConsentRevoked()
    }

    override fun onNativeRequestsAllowed() {
        nativeManager.onRequestsAllowed()
    }

    override fun appId(config: AdConfig): String = config.androidAppId

    internal override val declaredAppIdSource: String =
        "AndroidManifest.xml meta-data \"com.google.android.gms.ads.APPLICATION_ID\""

    internal override val declaredAppIdRequiredByPlatformSdk: Boolean = true
    internal override val declaredAppIdConsumerDescription: String =
        "Google Mobile Ads and UMP both read the application ID from the Android manifest."

    // A failure reading package manager state (a permission issue, a test environment without
    // one) is Unknown, not Missing: it is not evidence the manifest lacks the key, so it must
    // never be reported as a configuration gap -- see DeclaredAppId's KDoc.
    internal override fun declaredAppId(): DeclaredAppId = try {
        // A meta-data entry declared with an empty android:value is the same gap as an absent
        // key -- UMP cannot resolve an application from it either way.
        DeclaredAppId.ofDeclaredValue(
            appContext.packageManager
                .getApplicationInfo(appContext.packageName, PackageManager.GET_META_DATA)
                .metaData
                ?.getString("com.google.android.gms.ads.APPLICATION_ID")
        )
    } catch (t: Throwable) {
        DeclaredAppId.Unknown
    }

    override fun captureDiagnosticsSnapshotOnMain() {
        androidDiagnostics.captureSnapshotOnMain()
    }

    // Keep the acceptance watchdog independent of potentially blocking initialization.
    private val blockingInitializationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun initializeMobileAdsNative(
        config: AdConfig,
        requestedIdentity: AdInitializationConfigIdentity,
        markHandoff: suspend () -> Unit,
    ): NativeInitializationHandle {
        AdLogger.d("Android initializing MobileAds with global request configuration.")
        val requestConfig = requestedIdentity.globalRequestConfiguration.toAndroidRequestConfiguration()
        markHandoff()
        MobileAds.setRequestConfiguration(requestConfig)
        // The listener signals adapter readiness separately from the initialize call returning.
        val adapters = CompletableDeferred<Unit>()
        val accepted = blockingInitializationScope.async {
            MobileAds.initialize(appContext) { adapters.complete(Unit) }
        }
        // MUST stay bounded: a timeout is NOT a CancellationException (see awaitNativeCallback), so
        // it reaches the base class as a real, retryable failure. The requested identity is pinned
        // as handed-off before this call regardless, so retrying the SAME configuration is still
        // the correct next step, while a retry with a DIFFERENT one is refused deterministically.
        awaitNativeCallback(
            operation = "MobileAds.initialize",
            timeout = InitializationTimeouts.nativeInitialize
        ) {
            accepted.await()
        }
        // Applied at the accept point, not after the adapter callback, so they are in force for
        // every request once Ready is published — which no longer waits for every adapter.
        config.globalRequestConfiguration.publisherFirstPartyIdEnabled?.let {
            MobileAds.putPublisherFirstPartyIdEnabled(it)
        }
        config.globalRequestConfiguration.appMuted?.let {
            MobileAds.setAppMuted(it)
        }
        config.globalRequestConfiguration.appVolume?.let {
            MobileAds.setAppVolume(it.coerceIn(0f, 1f))
        }
        return NativeInitializationHandle(adapters)
    }

    /**
     * Applies a runtime request-configuration change.
     *
     * A whole `RequestConfiguration` is passed, built from the complete
     * [GlobalRequestConfiguration] the caller supplied, so any field they left at its default
     * is sent as that default rather than being left at a previously applied value. That is
     * the behaviour this SDK wants regardless of how GMA merges internally: the reference
     * documents the setter as "the global RequestConfiguration that will be used for every
     * AdRequest" but does not state replace-versus-merge, and the implementation delegates
     * into obfuscated internals, so do not assume either without testing on a device.
     *
     * The three settings that live outside `RequestConfiguration` — first-party ID and the
     * two audio controls — are applied the same way `initializeMobileAdsNative` applies them;
     * all three are documented as runtime-callable.
     */
    internal override suspend fun applyGlobalRequestConfigurationNative(
        configuration: GlobalRequestConfiguration,
    ) {
        MobileAds.setRequestConfiguration(configuration.toAndroidRequestConfiguration())
        configuration.publisherFirstPartyIdEnabled?.let { MobileAds.putPublisherFirstPartyIdEnabled(it) }
        configuration.appMuted?.let { MobileAds.setAppMuted(it) }
        configuration.appVolume?.let { MobileAds.setAppVolume(it.coerceIn(0f, 1f)) }
    }

    override fun banner(placement: AdPlacement): BannerAdController =
        registerBanner(placement) { owned ->
            AdLogger.d("Android banner controller created. placement=${owned.id}")
            AndroidBannerAdController(owned, mutableEvents, ::adRequestBlockedError, activityProvider)
        }

    override fun interstitial(placement: AdPlacement): InterstitialAdController =
        registerFullScreenSlot(placement, AdFormat.Interstitial) {
            AndroidInterstitialSlot(
                it, appContext, activityProvider, mutableEvents, ::adRequestBlockedError,
                ::onPresentationChanged, fullScreenArbiter, fullScreenAudioController
            )
        } as InterstitialAdController

    override fun rewarded(placement: AdPlacement): RewardedAdController =
        registerFullScreenSlot(placement, AdFormat.Rewarded) {
            AndroidRewardedSlot(
                it, appContext, activityProvider, mutableEvents, ::adRequestBlockedError,
                ::onPresentationChanged, fullScreenArbiter, fullScreenAudioController
            )
        } as RewardedAdController

    override fun rewardedInterstitial(placement: AdPlacement): RewardedInterstitialAdController =
        registerFullScreenSlot(placement, AdFormat.RewardedInterstitial) {
            AndroidRewardedInterstitialSlot(
                it, appContext, activityProvider, mutableEvents, ::adRequestBlockedError,
                ::onPresentationChanged, fullScreenArbiter, fullScreenAudioController
            )
        } as RewardedInterstitialAdController

    override fun appOpen(placement: AdPlacement): AppOpenAdController =
        registerFullScreenSlot(placement, AdFormat.AppOpen) {
            AndroidAppOpenSlot(
                it, appContext, activityProvider, mutableEvents, ::adRequestBlockedError,
                ::onPresentationChanged, fullScreenArbiter, fullScreenAudioController
            )
        } as AppOpenAdController
}
