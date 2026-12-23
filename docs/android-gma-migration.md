# Android GMA migration from AdMob CMP 2.8.0

GarbageCan1024 based this fork on upstream `2.8.0` (`9258aea`). Android uses
`com.google.android.gms:play-services-ads:25.6.0` and UMP 4.0.0. The common
Kotlin API, shared state machines, iOS bindings and iOS plugin implementation are unchanged.
See [NOTICE](../NOTICE) for attribution and [LICENSE](../LICENSE) for the license.

## Repository and identifiers

For closed testing, run `./gradlew publishLocalM2` in the fork. In the consuming
app's `settings.gradle.kts`, add this repository before `mavenCentral()` in
`dependencyResolutionManagement.repositories`. If you use the iOS linking plugin,
also add it to `pluginManagement.repositories` before the remote repositories.

```kotlin
mavenLocal {
    content {
        includeModuleByRegex("io[.]github[.]garbagecan1024", "admob-cmp(-.*)?")
        includeGroup("io.github.garbagecan1024.admob-cmp")
    }
}
```

Remove these local entries when switching to Maven Central.

* Replace the upstream dependency with `implementation("io.github.garbagecan1024:admob-cmp:2.8.0-gma.1")`.
  Use the same group and version for direct core or Compose dependencies.
* If you use the iOS linking plugin, switch to
  `id("io.github.garbagecan1024.admob-cmp") version "2.8.0-gma.1"`.
* Leave Kotlin imports under `dev.avinya.ads`. Remove any transitive upstream
  modules to avoid duplicate classes. Android-only consumers can omit the plugin.
* Fork versions follow `<upstream>-gma.<revision>`. Increment the revision
  for a new build on the same upstream release.

## Consumer migration

* Rebuild all Android consumers together, including precompiled wrappers.
  The SDK classes in four Android-specific signatures change JVM descriptors.
  Both `BannerAdController.currentAndroidBannerAd()` and `currentAndroidBannerView()`
  now return the same nullable `com.google.android.gms.ads.AdView`. Do not register
  a second ad or destroy the controller's view yourself.
  `AdSizePolicy.toAndroidAdSize()` returns `com.google.android.gms.ads.AdSize`.
  `AndroidNativeAdRenderLease.ad` uses `com.google.android.gms.ads.nativead.NativeAd`.
  Keep lease release and pool ownership unchanged.
* Build androidApp, shared and showcase against the projects in this checkout.
  Callers using only common composables and controllers need no source edits.
* In Tube1 and other external apps, switch all CMP artifacts together. Remove
  ads-mobile-sdk, any exclusions of play-services-ads and play-services-ads-lite,
  and direct imports from com.google.android.libraries.ads.mobile.sdk. Check
  the resolved runtime graph with both mediation adapter sets. Select the
  primary mediation stack in the app. This fork does not change that selection.
* Set `com.google.android.gms.ads.APPLICATION_ID` in the final app manifest to
  match `AdConfig.androidAppId`. The SDK checks the manifest during app startup,
  before the manager can report an invalid ID. Keep UMP consent before requests.
* The `skipUninitializedAdapters` request option has no equivalent in this SDK.
  Leave it false and await adapter readiness when needed. Publisher-provided IDs
  and category exclusions use the Ad Manager request builder.
* Recheck initialization, test-unit loads, display, revenue, rewards and
  dismissal on Android before rollout. Roll back the entire dependency set and
  rebuild the app to revert.

## Format details

* Banner uses one AdView for its entire lifetime. Disable server-side banner
  refresh in AdMob for placements whose refresh cadence is managed by BannerCore.
* Native requests use one AdLoader per creative so each click and impression
  keeps its instance ID. Sequential loading remains the default for mediation.
  `GoogleOnly` runs up to five separate loads in parallel on Android. Creatives
  may repeat across requests. Multi-image requests are now supported.

## Verification

Compare the two klib dumps against the 2.8.0 release and review the Android
JVM signatures separately. Running `checkKotlinAbi` alone checks the current
baseline and cannot detect an intentional change already included in that baseline.

```sh
./scripts/distribution/verify-public-api-compatibility.sh 2.8.0
git diff 2.8.0 -- admob-cmp-core/api/android admob-cmp-compose/api/android
./gradlew :admob-cmp-core:checkKotlinAbi :admob-cmp-compose:checkKotlinAbi
./gradlew :admob-cmp-core:testAndroidHostTest :admob-cmp-compose:testAndroidHostTest :showcase:testAndroidHostTest
./gradlew :androidApp:assembleDebug :androidApp:dependencies --configuration debugRuntimeClasspath
```

The Android API 36 emulator smoke test used `AdMob.manager(activity)`,
`debugAdConfig` and the six placements in `debugAdPlacements` with
[Google test ad units](https://developers.google.com/admob/android/test-ads).
Only the isolated test harness used `ConsentMode.SkipConsent`. GMA reported
25.6.0 and the manager reached `Ready`. Banner and all four full-screen
controllers returned `Loaded`. A visible native session slot reached `Ready`.
These checks cover loading only. Production consent, rendering, mediated
bidding, rewards and paid callbacks require separate device verification.
