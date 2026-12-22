// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads.nativead

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.avinya.ads.AdAttemptResult
import dev.avinya.ads.AdError
import dev.avinya.ads.AdEvent
import dev.avinya.ads.AdPlacement
import dev.avinya.ads.AdResponseInfo
import dev.avinya.ads.INTERNAL_LOAD_ERROR_CODE
import dev.avinya.ads.PaidEvent
import dev.avinya.ads.internal.NativeAdPlatform
import dev.avinya.ads.internal.NativeAdPlatformBatch
import dev.avinya.ads.internal.suspendSingleShot
import dev.avinya.ads.toAdError
import dev.avinya.ads.toAndroidAdRequest
import dev.avinya.ads.toAndroidNativeOptions
import dev.avinya.ads.toCommon
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.nativead.NativeAd
import java.util.IdentityHashMap
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class AndroidLoadedNativeAd(
    val ad: NativeAd,
    val responseInfo: AdResponseInfo?,
    val mediaInfo: NativeMediaInfo?,
    val events: AndroidNativeEvents = AndroidNativeEvents(),
) {
    internal val destroyGate = AndroidNativeDestroyGate()
}

internal class AndroidNativeDestroyGate {
    private val destroyed = AtomicBoolean(false)

    fun destroyOnce(block: () -> Unit) {
        if (destroyed.compareAndSet(false, true)) block()
    }
}

internal class AndroidNativeEvents {
    var impression: (() -> Unit)? = null
    var click: (() -> Unit)? = null
}

internal interface NativeAdLoaderCallback {
    fun onNativeAdLoaded(nativeAd: NativeAd, events: AndroidNativeEvents = AndroidNativeEvents())
    fun onAdFailedToLoad(adError: LoadAdError)
    fun onAdLoadingCompleted()
}

internal interface AndroidNativeAdLoaderFacade {
    fun loadOne(request: AdPlacement, callback: NativeAdLoaderCallback)
    fun loadMany(request: AdPlacement, count: Int, callback: NativeAdLoaderCallback)
}

private class GmaAndroidNativeAdLoaderFacade(private val context: Context) : AndroidNativeAdLoaderFacade {
    override fun loadOne(request: AdPlacement, callback: NativeAdLoaderCallback) =
        loadMany(request, 1, callback)

    // GMA routes clicks and impressions to an AdLoader, with no ad argument. Give each
    // creative its own listener so parallel Google-only fills retain their instance IDs.
    override fun loadMany(request: AdPlacement, count: Int, callback: NativeAdLoaderCallback) {
        val batch = NativeLoadBatch(count, callback)
        val options = request.nativeOptions.toAndroidNativeOptions()
        repeat(count) {
            val listener = NativeLoadListener(batch)
            AdLoader.Builder(context, request.androidAdUnitId)
                .withNativeAdOptions(options)
                .withAdListener(listener)
                .forNativeAd(listener::loaded)
                .build()
                .loadAd(request.requestOptions.toAndroidAdRequest())
        }
    }
}

internal class NativeLoadBatch(private var remaining: Int, private val callback: NativeAdLoaderCallback) {
    fun settle(deliver: (NativeAdLoaderCallback) -> Unit) {
        deliver(callback)
        if (--remaining == 0) callback.onAdLoadingCompleted()
    }
}

// GMA delivers AdListener callbacks on Main. Release the batch reference on settlement
// so a displayed ad cannot retain other results or the loading continuation.
internal class NativeLoadListener(private var batch: NativeLoadBatch?) : AdListener() {
    private val events = AndroidNativeEvents()

    fun loaded(ad: NativeAd) {
        val target = batch ?: return ad.destroy()
        batch = null
        target.settle { it.onNativeAdLoaded(ad, events) }
    }

    override fun onAdFailedToLoad(error: LoadAdError) {
        val target = batch ?: return
        batch = null
        target.settle { it.onAdFailedToLoad(error) }
    }

    override fun onAdClicked() { events.click?.invoke() }
    override fun onAdImpression() { events.impression?.invoke() }
}

internal class AndroidNativeAdPlatform(
    private val loader: AndroidNativeAdLoaderFacade,
) : NativeAdPlatform<AndroidLoadedNativeAd> {
    constructor(context: Context) : this(GmaAndroidNativeAdLoaderFacade(context))

    private val placementIds = Collections.synchronizedMap(IdentityHashMap<AndroidLoadedNativeAd, String>())

    override suspend fun load(
        placement: AdPlacement,
        count: Int,
        generation: Long,
    ): AdAttemptResult<NativeAdPlatformBatch<AndroidLoadedNativeAd>> {
        // `produced` and `delivered` are declared OUTSIDE withContext deliberately.
        //
        // A sequential batch loads one ad at a time through separately cancellable requests,
        // and each request's own cancellation handler knows only about its own pending list.
        // Cancel or time out midway — the coordinator's timeout spans the whole batch, and
        // Sequential is the default — and every ad already accumulated was neither returned
        // nor destroyed, while `placementIds` kept a strong reference to each one for the
        // process lifetime. Holding the list out here also covers the withContext return
        // itself, which discards its value if this caller was cancelled during the hop back.
        val produced = mutableListOf<AndroidLoadedNativeAd>()
        var delivered = false
        try {
            val result = withContext(Dispatchers.Main.immediate) {
                require(count > 0) { "Native-ad load count must be positive." }
                when (placement.nativeOptions.batching) {
                    NativeAdBatching.Sequential -> loadSequential(placement, count, produced)
                    NativeAdBatching.GoogleOnly -> {
                        require(count in 1..5) { "Google-only native-ad batches must request between 1 and 5 ads." }
                        loadRequest(placement, count, multiAd = true)
                            .also { if (it is AdAttemptResult.Success) produced += it.value.ads }
                    }
                }
            }
            delivered = true
            return result
        } finally {
            if (!delivered) produced.forEach(::destroy)
        }
    }

    private suspend fun loadSequential(
        placement: AdPlacement,
        count: Int,
        /** Caller-owned accumulator, so a cancellation mid-batch can still find these ads. */
        ads: MutableList<AndroidLoadedNativeAd>,
    ): AdAttemptResult<NativeAdPlatformBatch<AndroidLoadedNativeAd>> {
        repeat(count) {
            when (val next = loadRequest(placement, 1, multiAd = false)) {
                is AdAttemptResult.Failure -> {
                    if (ads.isEmpty()) return next
                    return AdAttemptResult.Success(NativeAdPlatformBatch(ads.toList(), next.error))
                }
                is AdAttemptResult.Success -> {
                    ads += next.value.ads
                    if (next.value.ads.isEmpty() || next.value.unfilledError != null) {
                        return AdAttemptResult.Success(NativeAdPlatformBatch(ads.toList(), next.value.unfilledError))
                    }
                }
            }
        }
        return AdAttemptResult.Success(NativeAdPlatformBatch(ads.toList(), null))
    }

    private suspend fun loadRequest(
        placement: AdPlacement,
        count: Int,
        multiAd: Boolean,
    ): AdAttemptResult<NativeAdPlatformBatch<AndroidLoadedNativeAd>> = suspendSingleShot { continuation ->
        val callbackState = Any()
        val pending = mutableListOf<AndroidLoadedNativeAd>()
        var cancelled = false
        var terminal = false
        var resumed = false
        var lastError: AdError? = null

        fun destroyAll(ads: List<AndroidLoadedNativeAd>) = ads.forEach(::destroy)

        continuation.invokeOnCancellation {
            val toDestroy = synchronized(callbackState) {
                cancelled = true
                val copy = pending.toList()
                pending.clear()
                copy
            }
            destroyAll(toDestroy)
        }

        val callback = object : NativeAdLoaderCallback {
            override fun onNativeAdLoaded(nativeAd: NativeAd, events: AndroidNativeEvents) {
                val loaded = AndroidLoadedNativeAd(
                    ad = nativeAd,
                    events = events,
                    responseInfo = nativeAd.responseInfo.toCommon(),
                    mediaInfo = nativeAd.readSessionMediaInfo(),
                )
                placementIds[loaded] = placement.id
                val accepted = synchronized(callbackState) {
                    if (cancelled || terminal || !continuation.isActive) false else {
                        pending += loaded
                        true
                    }
                }
                if (!accepted) destroy(loaded)
            }

            override fun onAdFailedToLoad(adError: LoadAdError) {
                synchronized(callbackState) {
                    if (!cancelled && !terminal) lastError = adError.toAdError()
                }
            }

            override fun onAdLoadingCompleted() {
                val result = synchronized(callbackState) {
                    if (terminal) return
                    terminal = true
                    val ads = pending.toList()
                    pending.clear()
                    if (cancelled || !continuation.isActive || resumed) {
                        ads to null
                    } else {
                        resumed = true
                        val unfilledError = if (ads.size < count) {
                            lastError ?: AdError(
                                code = INTERNAL_LOAD_ERROR_CODE,
                                message = "Native ad loader completed without filling every requested ad.",
                            )
                        } else {
                            null
                        }
                        val attempt = if (ads.isEmpty()) {
                            AdAttemptResult.Failure(requireNotNull(unfilledError))
                        } else {
                            AdAttemptResult.Success(NativeAdPlatformBatch(ads, unfilledError))
                        }
                        ads to attempt
                    }
                }
                val attempt = result.second
                if (attempt == null) {
                    // This callback decided not to resume at all (cancelled, or a terminal
                    // callback already settled the load), so nothing else will free the batch.
                    destroyAll(result.first)
                } else {
                    // onUndelivered frees the batch on every path where the value does not
                    // reach the waiter — losing the claim to a concurrent terminal callback, an
                    // already-cancelled waiter, or a cancellation landing in flight. Do NOT add
                    // a second `if (!resumed) destroyAll(...)` branch beside it: that was needed
                    // with tryResumeOnce, whose handler skipped the losing caller, and keeping
                    // it here would destroy the same batch twice (harmless only because
                    // destroyGate is idempotent, which is not a guarantee to lean on).
                    continuation.resume(attempt) { destroyAll(result.first) }
                }
            }
        }

        if (multiAd) loader.loadMany(placement, count, callback) else loader.loadOne(placement, callback)
    }

    override suspend fun bindEvents(ad: AndroidLoadedNativeAd, adInstanceId: String, emit: (AdEvent) -> Unit) {
        withContext(Dispatchers.Main.immediate) {
            val placementId = placementIds[ad] ?: ""
            ad.events.impression = { emit(AdEvent.Impression(adInstanceId = adInstanceId, placementId = placementId)) }
            ad.events.click = { emit(AdEvent.Clicked(adInstanceId = adInstanceId, placementId = placementId)) }
            ad.ad.setOnPaidEventListener { value ->
                emit(AdEvent.Paid(placementId, PaidEvent(placementId, value.toCommon(), ad.responseInfo), adInstanceId))
            }
        }
    }

    override fun destroy(ad: AndroidLoadedNativeAd) {
        ad.destroyGate.destroyOnce {
            placementIds.remove(ad)
            val teardown = {
                ad.events.click = null
                ad.events.impression = null
                ad.ad.setOnPaidEventListener(null)
                ad.ad.destroy()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) teardown() else Handler(Looper.getMainLooper()).post(teardown)
        }
    }

    override fun responseInfo(ad: AndroidLoadedNativeAd): AdResponseInfo? = ad.responseInfo
    override fun mediaInfo(ad: AndroidLoadedNativeAd): NativeMediaInfo? = ad.mediaInfo
}

@Suppress("USELESS_ELVIS", "USELESS_CAST")
private fun NativeAd.readSessionMediaInfo(): NativeMediaInfo? {
    val mediaContent = mediaContent ?: return null
    return NativeMediaInfo(
        aspectRatio = (mediaContent.aspectRatio as? Float)?.takeIf { it > 0f },
        hasVideoContent = mediaContent.hasVideoContent(),
        durationSeconds = mediaContent.duration.takeIf { it > 0f }?.toDouble(),
    )
}
