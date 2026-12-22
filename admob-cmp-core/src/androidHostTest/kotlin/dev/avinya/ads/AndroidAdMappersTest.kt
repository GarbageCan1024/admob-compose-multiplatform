// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import com.google.android.gms.ads.AgeRestrictedTreatment as GmaAgeRestrictedTreatment
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.MobileAds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidAdMappersTest {

    private fun loadAdError(code: Int): LoadAdError =
        LoadAdError(code, "test failure", MobileAds.ERROR_DOMAIN, null, null)

    @Test
    fun `maps every common age treatment to the matching GMA value`() {
        val expected = mapOf(
            AgeRestrictedTreatment.Unspecified to GmaAgeRestrictedTreatment.UNSPECIFIED,
            AgeRestrictedTreatment.Child to GmaAgeRestrictedTreatment.CHILD,
            AgeRestrictedTreatment.Teen to GmaAgeRestrictedTreatment.TEEN,
        )

        for ((common, gma) in expected) {
            val mapped = GlobalRequestConfiguration(
                ageRestrictedTreatment = common,
            ).toAndroidRequestConfiguration()

            assertEquals(gma, mapped.ageRestrictedTreatment)
        }
    }

    @Test
    fun `maps load error code to shared retry name`() {
        val mapped = loadAdError(AdRequest.ERROR_CODE_NETWORK_ERROR).toAdError()
        assertEquals("NETWORK_ERROR", mapped.code)
        assertEquals("test failure", mapped.message)
    }

    @Test
    fun `transient load failures are classified retryable`() {
        val retryable = listOf(
            AdRequest.ERROR_CODE_NETWORK_ERROR,
            AdRequest.ERROR_CODE_INTERNAL_ERROR
        )
        for (code in retryable) {
            val mapped = loadAdError(code).toAdError()
            assertTrue(
                mapped.isRetryableLoadFailure(),
                "$code mapped to '${mapped.code}', which the retry policy does not accept"
            )
        }
    }

    @Test
    fun `no fill is never retried`() {
        // NO_FILL means the ad server had no inventory for this request. Retrying it
        // burns requests and depresses fill rate rather than recovering anything.
        val mapped = loadAdError(AdRequest.ERROR_CODE_NO_FILL).toAdError()
        assertEquals("NO_FILL", mapped.code)
        assertFalse(mapped.isRetryableLoadFailure())
    }

    @Test
    fun `permanent configuration failures are not retried`() {
        val permanent = listOf(
            AdRequest.ERROR_CODE_INVALID_REQUEST,
            AdRequest.ERROR_CODE_APP_ID_MISSING,
            AdRequest.ERROR_CODE_INVALID_AD_STRING
        )
        for (code in permanent) {
            assertFalse(
                loadAdError(code).toAdError().isRetryableLoadFailure(),
                "$code should not be retried"
            )
        }
    }

    @Test
    fun `unknown and adapter-specific codes cannot trigger Google retries`() {
        val adapterError = LoadAdError(AdRequest.ERROR_CODE_NETWORK_ERROR, "adapter", "third.party", null, null)
        assertFalse(adapterError.toAdError().isRetryableLoadFailure())
        assertEquals("GMA_1234", loadAdError(1234).toAdError().code)
        assertFalse(loadAdError(5).toAdError().isRetryableLoadFailure())
        assertEquals("MEDIATION_NO_FILL", loadAdError(AdRequest.ERROR_CODE_MEDIATION_NO_FILL).toAdError().code)
    }
}
