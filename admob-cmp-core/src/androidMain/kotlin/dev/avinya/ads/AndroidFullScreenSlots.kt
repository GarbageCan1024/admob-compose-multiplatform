// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.avinya.ads.internal.AudioRestoreHandle
import dev.avinya.ads.internal.FullScreenAudioController
import dev.avinya.ads.internal.FullScreenPresentationArbiter
import dev.avinya.ads.internal.FullScreenPresentationHandle
import dev.avinya.ads.internal.FullScreenSlotCore
import dev.avinya.ads.internal.RewardDelivery
import dev.avinya.ads.internal.suspendSingleShot
import com.google.android.gms.ads.AdError as GmaAdError
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.OnPaidEventListener
import com.google.android.gms.ads.OnUserEarnedRewardListener
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.appopen.AppOpenAd.AppOpenAdLoadCallback
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
import com.google.android.gms.ads.rewardedinterstitial.RewardedInterstitialAd
import com.google.android.gms.ads.rewardedinterstitial.RewardedInterstitialAdLoadCallback
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext

/**
 * The global audio state the manager actually applied to GMA at initialization.
 *
 * Android GMA exposes only `setAppMuted` / `setAppVolume` — there are **no
 * getters** (verified against play-services-ads 25.6.0). So unlike iOS, this platform cannot read the
 * pre-override state and must reassert the manager's effective configuration instead. `null`
 * means the host never configured that property, in which case GMA's own defaults apply.
 *
 * Consequence worth knowing: a host that calls `MobileAds.setAppMuted` directly, outside this
 * SDK, will have that value overwritten the first time a full-screen ad with an audio override is
 * dismissed. Configure audio through [AdConfig.globalRequestConfiguration] instead.
 */
internal fun GlobalRequestConfiguration?.effectiveAudioMuted(): Boolean = this?.appMuted ?: false

/** @see effectiveAudioMuted */
internal fun GlobalRequestConfiguration?.effectiveAudioVolume(): Float =
    (this?.appVolume ?: 1.0f).coerceIn(0f, 1f)

/**
 * @param appliedGlobalConfig the global request configuration accepted by
 *   `AdManager.initialize()`, or `null` before initialization completes. Read at *restore* time,
 *   not construction time, because slots are created before initialization finishes.
 */
internal class AndroidFullScreenAudioController(
    private val appliedGlobalConfig: () -> GlobalRequestConfiguration?
) : FullScreenAudioController {
    override suspend fun applyOverrides(options: FullScreenAdOptions): AudioRestoreHandle? {
        if (options.audioMuted == null && options.audioVolume == null) return null
        options.audioMuted?.let { MobileAds.setAppMuted(it) }
        options.audioVolume?.let { MobileAds.setAppVolume(it.coerceIn(0f, 1f)) }
        return AudioRestoreHandle {
            audioRestoreOnMain {
                // Read INSIDE the hop: the manager's applied identity is a non-volatile field
                // written on Main, and restore() can be invoked from a GMA callback thread. On
                // Main both the write and this read are same-thread, so no volatile is needed.
                //
                // Restoring the manager's configured state, NOT hardcoded unmuted/1.0f: the
                // previous code permanently discarded a host's non-default global audio settings
                // after the first ad. Only properties this presentation overrode are reverted.
                val applied = appliedGlobalConfig()
                options.audioMuted?.let { MobileAds.setAppMuted(applied.effectiveAudioMuted()) }
                options.audioVolume?.let {
                    MobileAds.setAppVolume(applied.effectiveAudioVolume())
                }
            }
        }
    }
}

private val fullScreenAudioHandler = Handler(Looper.getMainLooper())

/**
 * Immediate when already on Main.
 *
 * Immediacy matters here beyond convention: a plain `post` could be overtaken by the *next*
 * `show()`, whose override is applied on `Dispatchers.Main.immediate`, leaving the restore to land
 * after it and revert the new presentation's audio.
 */
private fun audioRestoreOnMain(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        fullScreenAudioHandler.post(block)
    }
}

internal class AndroidInterstitialSlot(
    placement: AdPlacement,
    private val appContext: Context,
    private val activityProvider: () -> Activity?,
    globalEvents: MutableSharedFlow<AdEvent>,
    adRequestBlockedError: () -> AdError?,
    onPresentationChanged: (Int) -> Unit,
    arbiter: FullScreenPresentationArbiter,
    audioController: FullScreenAudioController
) : FullScreenSlotCore<InterstitialAd>(
    placement,
    globalEvents,
    adRequestBlockedError,
    onPresentationChanged = onPresentationChanged,
    arbiter = arbiter,
    audioController = audioController
), InterstitialAdController {

    override suspend fun loadAd(requestOptions: AdRequestOptions): AdAttemptResult<InterstitialAd> =
        withContext(Dispatchers.Main.immediate) {
            suspendSingleShot { continuation ->
                InterstitialAd.load(
                    appContext,
                    placement.androidAdUnitId,
                    requestOptions.toAndroidAdRequest(),
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            continuation.resume(AdAttemptResult.Success(ad))
                        }
                        override fun onAdFailedToLoad(adError: LoadAdError) {
                            continuation.resume(AdAttemptResult.Failure(adError.toAdError()))
                        }
                    }
                )
            }
        }

    override suspend fun presentAd(
        loaded: InterstitialAd,
        options: FullScreenAdOptions,
        presentation: FullScreenPresentationHandle,
        rewardDelivery: RewardDelivery?
    ): AdShowResult {
        val activity = withContext(Dispatchers.Main.immediate) { activityProvider() }
            ?: return AdShowResult.Failed(AdError.message("No current Android Activity."))
        return presentWithCallbacks(presentation, { loaded.responseInfo.toCommon() }) { callback, paid ->
            loaded.setImmersiveMode(options.immersiveMode)
            loaded.fullScreenContentCallback = callback
            loaded.setOnPaidEventListener(paid)
            loaded.show(activity)
        }
    }

    override fun onAdLoaded(ad: InterstitialAd, requestOptions: AdRequestOptions) {
        (requestOptions.placementId ?: placement.requestOptions.placementId)?.let { ad.placementId = it }
    }

    override fun destroyAd(ad: InterstitialAd) = Unit

    override fun getResponseInfo(ad: InterstitialAd): AdResponseInfo? = ad.responseInfo.toCommon()

    override fun canPresent(): AdError? = if (activityProvider() != null) null else AdError.message("No current Android Activity.")

    // No Activity: report foreground so canPresent() fails at once with its own, accurate error.
    override suspend fun isAppForegroundForPresentation(): Boolean =
        activityProvider()?.isForegroundForFullScreenAd() ?: true
}

internal class AndroidRewardedSlot(
    placement: AdPlacement,
    private val appContext: Context,
    private val activityProvider: () -> Activity?,
    globalEvents: MutableSharedFlow<AdEvent>,
    adRequestBlockedError: () -> AdError?,
    onPresentationChanged: (Int) -> Unit,
    arbiter: FullScreenPresentationArbiter,
    audioController: FullScreenAudioController
) : FullScreenSlotCore<RewardedAd>(
    placement,
    globalEvents,
    adRequestBlockedError,
    onPresentationChanged = onPresentationChanged,
    arbiter = arbiter,
    audioController = audioController
), RewardedAdController {

    override suspend fun show(
        options: FullScreenAdOptions,
        onRewardEarned: (AdReward) -> Unit
    ): AdShowResult = showRewarded(options, onRewardEarned)

    override fun destroyAfterPresentation(wasShown: Boolean): Boolean = !wasShown

    override suspend fun loadAd(requestOptions: AdRequestOptions): AdAttemptResult<RewardedAd> =
        withContext(Dispatchers.Main.immediate) {
            suspendSingleShot { continuation ->
                RewardedAd.load(
                    appContext,
                    placement.androidAdUnitId,
                    requestOptions.toAndroidAdRequest(),
                    object : RewardedAdLoadCallback() {
                        override fun onAdLoaded(ad: RewardedAd) {
                            continuation.resume(AdAttemptResult.Success(ad))
                        }
                        override fun onAdFailedToLoad(adError: LoadAdError) {
                            continuation.resume(AdAttemptResult.Failure(adError.toAdError()))
                        }
                    }
                )
            }
        }

    override suspend fun presentAd(
        loaded: RewardedAd,
        options: FullScreenAdOptions,
        presentation: FullScreenPresentationHandle,
        rewardDelivery: RewardDelivery?
    ): AdShowResult {
        val activity = activityProvider() ?: return AdShowResult.Failed(AdError.message("No current Android Activity."))
        return presentWithCallbacks(presentation, { loaded.responseInfo.toCommon() }) { callback, paid ->
            loaded.setImmersiveMode(options.immersiveMode)
            loaded.fullScreenContentCallback = callback
            loaded.setOnPaidEventListener(paid)
            options.serverSideVerification?.let {
                val builder = ServerSideVerificationOptions.Builder()
                it.userId?.let(builder::setUserId)
                it.customData?.let(builder::setCustomData)
                loaded.setServerSideVerificationOptions(builder.build())
            }
            loaded.show(activity, rewardListener(rewardDelivery))
        }
    }


    override fun onAdLoaded(ad: RewardedAd, requestOptions: AdRequestOptions) {
        (requestOptions.placementId ?: placement.requestOptions.placementId)?.let { ad.placementId = it }
    }

    override fun destroyAd(ad: RewardedAd) = Unit

    override fun getResponseInfo(ad: RewardedAd): AdResponseInfo? = ad.responseInfo.toCommon()

    override fun canPresent(): AdError? = if (activityProvider() != null) null else AdError.message("No current Android Activity.")

    // No Activity: report foreground so canPresent() fails at once with its own, accurate error.
    override suspend fun isAppForegroundForPresentation(): Boolean =
        activityProvider()?.isForegroundForFullScreenAd() ?: true
}

internal class AndroidRewardedInterstitialSlot(
    placement: AdPlacement,
    private val appContext: Context,
    private val activityProvider: () -> Activity?,
    globalEvents: MutableSharedFlow<AdEvent>,
    adRequestBlockedError: () -> AdError?,
    onPresentationChanged: (Int) -> Unit,
    arbiter: FullScreenPresentationArbiter,
    audioController: FullScreenAudioController
) : FullScreenSlotCore<RewardedInterstitialAd>(
    placement,
    globalEvents,
    adRequestBlockedError,
    onPresentationChanged = onPresentationChanged,
    arbiter = arbiter,
    audioController = audioController
), RewardedInterstitialAdController {

    override suspend fun show(
        options: FullScreenAdOptions,
        onRewardEarned: (AdReward) -> Unit
    ): AdShowResult = showRewarded(options, onRewardEarned)

    override fun destroyAfterPresentation(wasShown: Boolean): Boolean = !wasShown

    override suspend fun loadAd(requestOptions: AdRequestOptions): AdAttemptResult<RewardedInterstitialAd> =
        withContext(Dispatchers.Main.immediate) {
            suspendSingleShot { continuation ->
                RewardedInterstitialAd.load(
                    appContext,
                    placement.androidAdUnitId,
                    requestOptions.toAndroidAdRequest(),
                    object : RewardedInterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: RewardedInterstitialAd) {
                            continuation.resume(AdAttemptResult.Success(ad))
                        }
                        override fun onAdFailedToLoad(adError: LoadAdError) {
                            continuation.resume(AdAttemptResult.Failure(adError.toAdError()))
                        }
                    }
                )
            }
        }

    override suspend fun presentAd(
        loaded: RewardedInterstitialAd,
        options: FullScreenAdOptions,
        presentation: FullScreenPresentationHandle,
        rewardDelivery: RewardDelivery?
    ): AdShowResult {
        val activity = activityProvider() ?: return AdShowResult.Failed(AdError.message("No current Android Activity."))
        return presentWithCallbacks(presentation, { loaded.responseInfo.toCommon() }) { callback, paid ->
            loaded.setImmersiveMode(options.immersiveMode)
            loaded.fullScreenContentCallback = callback
            loaded.setOnPaidEventListener(paid)
            options.serverSideVerification?.let {
                val builder = ServerSideVerificationOptions.Builder()
                it.userId?.let(builder::setUserId)
                it.customData?.let(builder::setCustomData)
                loaded.setServerSideVerificationOptions(builder.build())
            }
            loaded.show(activity, rewardListener(rewardDelivery))
        }
    }


    override fun onAdLoaded(ad: RewardedInterstitialAd, requestOptions: AdRequestOptions) {
        (requestOptions.placementId ?: placement.requestOptions.placementId)?.let { ad.placementId = it }
    }

    override fun destroyAd(ad: RewardedInterstitialAd) = Unit

    override fun getResponseInfo(ad: RewardedInterstitialAd): AdResponseInfo? = ad.responseInfo.toCommon()

    override fun canPresent(): AdError? = if (activityProvider() != null) null else AdError.message("No current Android Activity.")

    // No Activity: report foreground so canPresent() fails at once with its own, accurate error.
    override suspend fun isAppForegroundForPresentation(): Boolean =
        activityProvider()?.isForegroundForFullScreenAd() ?: true
}

@OptIn(ExperimentalTime::class)
internal class AndroidAppOpenSlot(
    placement: AdPlacement,
    private val appContext: Context,
    private val activityProvider: () -> Activity?,
    globalEvents: MutableSharedFlow<AdEvent>,
    adRequestBlockedError: () -> AdError?,
    onPresentationChanged: (Int) -> Unit,
    arbiter: FullScreenPresentationArbiter,
    audioController: FullScreenAudioController
) : FullScreenSlotCore<AppOpenAd>(
    placement,
    globalEvents,
    adRequestBlockedError,
    onPresentationChanged = onPresentationChanged,
    arbiter = arbiter,
    audioController = audioController
), AppOpenAdController {

    override fun ttl(): Duration = placement.cachePolicy.expirationPolicy.appOpenTtl

    override suspend fun loadAd(requestOptions: AdRequestOptions): AdAttemptResult<AppOpenAd> =
        withContext(Dispatchers.Main.immediate) {
            suspendSingleShot { continuation ->
                AppOpenAd.load(
                    appContext,
                    placement.androidAdUnitId,
                    requestOptions.toAndroidAdRequest(),
                    object : AppOpenAdLoadCallback() {
                        override fun onAdLoaded(ad: AppOpenAd) {
                            continuation.resume(AdAttemptResult.Success(ad))
                        }
                        override fun onAdFailedToLoad(adError: LoadAdError) {
                            continuation.resume(AdAttemptResult.Failure(adError.toAdError()))
                        }
                    }
                )
            }
        }

    override suspend fun presentAd(
        loaded: AppOpenAd,
        options: FullScreenAdOptions,
        presentation: FullScreenPresentationHandle,
        rewardDelivery: RewardDelivery?
    ): AdShowResult {
        val activity = withContext(Dispatchers.Main.immediate) { activityProvider() }
            ?: return AdShowResult.Failed(AdError.message("No current Android Activity."))
        return presentWithCallbacks(presentation, { loaded.responseInfo.toCommon() }) { callback, paid ->
            loaded.setImmersiveMode(options.immersiveMode)
            loaded.fullScreenContentCallback = callback
            loaded.setOnPaidEventListener(paid)
            loaded.show(activity)
        }
    }

    override fun onAdLoaded(ad: AppOpenAd, requestOptions: AdRequestOptions) {
        (requestOptions.placementId ?: placement.requestOptions.placementId)?.let { ad.placementId = it }
    }

    override fun destroyAd(ad: AppOpenAd) = Unit

    override fun getResponseInfo(ad: AppOpenAd): AdResponseInfo? = ad.responseInfo.toCommon()

    override fun canPresent(): AdError? = if (activityProvider() != null) null else AdError.message("No current Android Activity.")

    // No Activity: report foreground so canPresent() fails at once with its own, accurate error.
    override suspend fun isAppForegroundForPresentation(): Boolean =
        activityProvider()?.isForegroundForFullScreenAd() ?: true
}

// GMA full-screen ads have no destroy method. The slot releases its reference after use.
// Keep late rewards and paid events deliverable to the original presentation.
private fun rewardListener(delivery: RewardDelivery?) = OnUserEarnedRewardListener { item ->
    delivery?.deliver(AdReward(item.amount.toLong() * 1_000_000L, item.type))
}

private suspend fun <T : Any> FullScreenSlotCore<T>.presentWithCallbacks(
    presentation: FullScreenPresentationHandle,
    responseInfo: () -> AdResponseInfo?,
    show: (FullScreenContentCallback, OnPaidEventListener) -> Unit,
): AdShowResult = withContext(Dispatchers.Main.immediate) {
    suspendSingleShot<AdShowResult> { continuation ->
        continuation.invokeOnCancellation { presentation.closeIfCoreOwned() }
        if (!continuation.isActive) return@suspendSingleShot
        val info = responseInfo()
        val paid = OnPaidEventListener { value ->
            emit(AdEvent.Paid(placement.id, PaidEvent(placement.id, value.toCommon(), info)))
        }
        val callback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() = emit(AdEvent.OpenedFullScreen(placement.id))
            override fun onAdImpression() = emit(AdEvent.Impression(placement.id))
            override fun onAdClicked() = emit(AdEvent.Clicked(placement.id))

            override fun onAdDismissedFullScreenContent() {
                if (presentation.close(wasShown = true)) {
                    emit(AdEvent.ClosedFullScreen(placement.id))
                    continuation.resume(AdShowResult.Shown)
                }
            }

            override fun onAdFailedToShowFullScreenContent(error: GmaAdError) {
                if (presentation.close(wasShown = false)) {
                    val failure = error.toAdError()
                    emit(AdEvent.ShowFailed(placement.id, failure))
                    continuation.resume(AdShowResult.Failed(failure))
                }
            }
        }
        if (presentation.tryHandOffToCallbacks()) show(callback, paid)
    }
}
