// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import android.os.Bundle
import dev.avinya.ads.nativead.AdChoicesPlacement
import dev.avinya.ads.nativead.NativeAdOptions
import dev.avinya.ads.nativead.NativeMediaAspectRatio
import dev.avinya.ads.nativead.SwipeGestureDirection
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.AbstractAdRequestBuilder
import com.google.android.gms.ads.AdError as GmaAdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdValue as GmaAdValue
import com.google.android.gms.ads.AdapterResponseInfo as GmaAdSourceResponseInfo
import com.google.android.gms.ads.AgeRestrictedTreatment as GmaAgeRestrictedTreatment
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration as GmaRequestConfiguration
import com.google.android.gms.ads.ResponseInfo as GmaResponseInfo
import com.google.android.gms.ads.VideoOptions as GmaVideoOptions
import com.google.android.gms.ads.admanager.AdManagerAdRequest
import com.google.android.gms.ads.nativead.NativeAdOptions as GmaNativeAdOptions

internal fun AdRequestOptions.toAndroidAdRequest(): AdRequest {
    if (skipUninitializedAdapters) {
        AdLogger.w("skipUninitializedAdapters is unavailable in play-services-ads. Wait for adapter readiness before loading.")
    }
    if (publisherProvidedId != null || categoryExclusions.isNotEmpty()) {
        val builder = AdManagerAdRequest.Builder().applyOptions(this)
        categoryExclusions.forEach(builder::addCategoryExclusion)
        publisherProvidedId?.let(builder::setPublisherProvidedId)
        return builder.build()
    }
    return AdRequest.Builder().applyOptions(this).build()
}

internal fun NativeAdOptions.toAndroidNativeOptions(): GmaNativeAdOptions {
    val builder = GmaNativeAdOptions.Builder()
    builder.setReturnUrlsForImageAssets(disableImageLoading)
    builder.setRequestMultipleImages(requestMultipleImages)
    builder.setMediaAspectRatio(mediaAspectRatio.toAndroid())
    builder.setAdChoicesPlacement(adChoicesPlacement.toAndroid())
    builder.setVideoOptions(
        GmaVideoOptions.Builder()
            .setStartMuted(videoOptions.startMuted)
            .setCustomControlsRequested(videoOptions.customControlsRequested)
            .setClickToExpandRequested(videoOptions.clickToExpandRequested)
            .build()
    )
    customClickGesture?.let {
        builder.enableCustomClickGestureDirection(it.direction.toAndroid(), it.tapsAllowed)
    }
    return builder.build()
}

private fun <T : AbstractAdRequestBuilder<T>> T.applyOptions(options: AdRequestOptions): T {
    options.keywords.forEach(::addKeyword)
    options.contentUrl?.let(::setContentUrl)
    if (options.neighboringContentUrls.isNotEmpty()) setNeighboringContentUrls(options.neighboringContentUrls.toList())
    options.requestAgent?.let(::setRequestAgent)
    options.customTargeting.forEach { (key, values) ->
        if (values.size == 1) addCustomTargeting(key, values.first()) else addCustomTargeting(key, values)
    }
    if (options.googleExtras.isNotEmpty()) {
        val bundle = Bundle()
        options.googleExtras.forEach { (key, value) -> bundle.putString(key, value) }
        addNetworkExtrasBundle(AdMobAdapter::class.java, bundle)
    }
    options.placementId?.let(::setPlacementId)
    return this
}

internal fun GlobalRequestConfiguration.toAndroidRequestConfiguration(): GmaRequestConfiguration {
    val builder = GmaRequestConfiguration.Builder()
        .setTestDeviceIds(testDeviceIds)
        .setAgeRestrictedTreatment(ageRestrictedTreatment.toAndroid())
        .setMaxAdContentRating(maxAdContentRating.toAndroid())
        .setPublisherPrivacyPersonalizationState(publisherPrivacyPersonalizationState.toAndroid())
    return builder.build()
}

private fun AgeRestrictedTreatment.toAndroid(): GmaAgeRestrictedTreatment = when (this) {
    AgeRestrictedTreatment.Unspecified -> GmaAgeRestrictedTreatment.UNSPECIFIED
    AgeRestrictedTreatment.Child -> GmaAgeRestrictedTreatment.CHILD
    AgeRestrictedTreatment.Teen -> GmaAgeRestrictedTreatment.TEEN
}

private fun MaxAdContentRating.toAndroid(): String = when (this) {
    MaxAdContentRating.Unspecified -> GmaRequestConfiguration.MAX_AD_CONTENT_RATING_UNSPECIFIED
    MaxAdContentRating.General -> GmaRequestConfiguration.MAX_AD_CONTENT_RATING_G
    MaxAdContentRating.ParentalGuidance -> GmaRequestConfiguration.MAX_AD_CONTENT_RATING_PG
    MaxAdContentRating.Teen -> GmaRequestConfiguration.MAX_AD_CONTENT_RATING_T
    MaxAdContentRating.MatureAudience -> GmaRequestConfiguration.MAX_AD_CONTENT_RATING_MA
}

private fun PublisherPrivacyPersonalizationState.toAndroid(): GmaRequestConfiguration.PublisherPrivacyPersonalizationState = when (this) {
    PublisherPrivacyPersonalizationState.Default -> GmaRequestConfiguration.PublisherPrivacyPersonalizationState.DEFAULT
    PublisherPrivacyPersonalizationState.Enabled -> GmaRequestConfiguration.PublisherPrivacyPersonalizationState.ENABLED
    PublisherPrivacyPersonalizationState.Disabled -> GmaRequestConfiguration.PublisherPrivacyPersonalizationState.DISABLED
}

internal fun NativeMediaAspectRatio.toAndroid(): Int = when (this) {
    NativeMediaAspectRatio.Unknown -> GmaNativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_UNKNOWN
    NativeMediaAspectRatio.Any -> GmaNativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_ANY
    NativeMediaAspectRatio.Landscape -> GmaNativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_LANDSCAPE
    NativeMediaAspectRatio.Portrait -> GmaNativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_PORTRAIT
    NativeMediaAspectRatio.Square -> GmaNativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_SQUARE
}

internal fun AdChoicesPlacement.toAndroid(): Int = when (this) {
    AdChoicesPlacement.TopLeft -> GmaNativeAdOptions.ADCHOICES_TOP_LEFT
    AdChoicesPlacement.TopRight -> GmaNativeAdOptions.ADCHOICES_TOP_RIGHT
    AdChoicesPlacement.BottomRight -> GmaNativeAdOptions.ADCHOICES_BOTTOM_RIGHT
    AdChoicesPlacement.BottomLeft -> GmaNativeAdOptions.ADCHOICES_BOTTOM_LEFT
}

internal fun SwipeGestureDirection.toAndroid(): Int = when (this) {
    SwipeGestureDirection.Right -> GmaNativeAdOptions.SWIPE_GESTURE_DIRECTION_RIGHT
    SwipeGestureDirection.Left -> GmaNativeAdOptions.SWIPE_GESTURE_DIRECTION_LEFT
    SwipeGestureDirection.Up -> GmaNativeAdOptions.SWIPE_GESTURE_DIRECTION_UP
    SwipeGestureDirection.Down -> GmaNativeAdOptions.SWIPE_GESTURE_DIRECTION_DOWN
}

// Adapter-specific domains may reuse Google's integer codes with different meanings.
internal fun LoadAdError.toAdError(): AdError {
    val name = if (domain != MobileAds.ERROR_DOMAIN) "$domain:$code" else when (code) {
        AdRequest.ERROR_CODE_INTERNAL_ERROR -> "INTERNAL_ERROR"
        AdRequest.ERROR_CODE_INVALID_REQUEST -> "INVALID_REQUEST"
        AdRequest.ERROR_CODE_NETWORK_ERROR -> "NETWORK_ERROR"
        AdRequest.ERROR_CODE_NO_FILL -> "NO_FILL"
        AdRequest.ERROR_CODE_APP_ID_MISSING -> "APP_ID_MISSING"
        AdRequest.ERROR_CODE_REQUEST_ID_MISMATCH -> "REQUEST_ID_MISMATCH"
        AdRequest.ERROR_CODE_INVALID_AD_STRING -> "INVALID_AD_STRING"
        AdRequest.ERROR_CODE_MEDIATION_NO_FILL -> "MEDIATION_NO_FILL"
        else -> "GMA_$code"
    }
    return AdError(code = name, message = message, responseInfo = responseInfo.toCommon())
}

internal fun GmaAdError.toAdError(): AdError {
    val name = if (domain != MobileAds.ERROR_DOMAIN) "$domain:$code" else when (code) {
        FullScreenContentCallback.ERROR_CODE_INTERNAL_ERROR -> "INTERNAL_ERROR"
        FullScreenContentCallback.ERROR_CODE_AD_REUSED -> "AD_REUSED"
        FullScreenContentCallback.ERROR_CODE_NOT_READY -> "NOT_READY"
        FullScreenContentCallback.ERROR_CODE_APP_NOT_FOREGROUND -> "APP_NOT_FOREGROUND"
        FullScreenContentCallback.ERROR_CODE_MEDIATION_SHOW_ERROR -> "MEDIATION_SHOW_ERROR"
        else -> code.toString()
    }
    return AdError(code = name, message = message)
}

// AdResponseInfo is declared Compose-stable on the promise that it's deeply immutable
// (compose_compiler_config.conf). That promise depends on this constructor: `extras` and
// `adNetworkResponseInfos` below must stay genuinely immutable collections (toStringMap()
// returns an immutable Map via associateWith; mapNotNull returns an immutable List) — never
// pass a MutableMap/MutableList here.
internal fun GmaResponseInfo?.toCommon(): AdResponseInfo? = this?.let {
    AdResponseInfo(
        responseId = responseId,
        adapterClassName = mediationAdapterClassName,
        extras = responseExtras.toStringMap(),
        loadedAdNetworkResponseInfo = loadedAdapterResponseInfo.toCommon(),
        adNetworkResponseInfos = adapterResponses.mapNotNull { source -> source.toCommon() }
    )
}

private fun GmaAdSourceResponseInfo?.toCommon(): AdNetworkResponseInfo? = this?.let {
    AdNetworkResponseInfo(
        adapterClassName = adapterClassName,
        latencyMillis = latencyMillis,
        error = adError?.let { error -> AdError(code = error.code.toString(), message = error.message) },
        adSourceName = adSourceName,
        adSourceId = adSourceId,
        adSourceInstanceName = adSourceInstanceName,
        adSourceInstanceId = adSourceInstanceId
    )
}

internal fun GmaAdValue.toCommon(): AdValue =
    AdValue(valueMicros = valueMicros, currencyCode = currencyCode, precision = precisionType.toCommon())

private fun Int.toCommon(): AdValuePrecision = when (this) {
    GmaAdValue.PrecisionType.ESTIMATED -> AdValuePrecision.Estimated
    GmaAdValue.PrecisionType.PUBLISHER_PROVIDED -> AdValuePrecision.PublisherProvided
    GmaAdValue.PrecisionType.PRECISE -> AdValuePrecision.Precise
    else -> AdValuePrecision.Unknown
}

private fun Bundle?.toStringMap(): Map<String, String> {
    if (this == null || isEmpty) return emptyMap()
    return keySet().associateWith { key -> untypedValue(key)?.toString().orEmpty() }
}

/**
 * `Bundle.get(String)` is deprecated as of API 33, but Android provides no
 * type-safe replacement when a bundle intentionally contains heterogeneous
 * response metadata from a third-party SDK.
 */
@Suppress("DEPRECATION")
private fun Bundle.untypedValue(key: String): Any? = get(key)
