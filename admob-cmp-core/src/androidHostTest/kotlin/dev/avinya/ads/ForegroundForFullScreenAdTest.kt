// Modified by GarbageCan1024 from AdMob CMP 2.8.0 under Apache-2.0.
package dev.avinya.ads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pins the conservative foreground checks used before showing a full-screen ad. */
class ForegroundForFullScreenAdTest {

    @Test
    fun `interactive unlocked and foreground importance is foreground`() {
        assertTrue(isForegroundForFullScreenAd(interactive = true, keyguardLocked = false, importance = 100))
    }

    @Test
    fun `screen off is not foreground`() {
        assertFalse(isForegroundForFullScreenAd(interactive = false, keyguardLocked = false, importance = 100))
    }

    @Test
    fun `locked keyguard is not foreground`() {
        assertFalse(isForegroundForFullScreenAd(interactive = true, keyguardLocked = true, importance = 100))
    }

    @Test
    fun `any importance other than foreground is not foreground`() {
        // 125 = FOREGROUND_SERVICE, 200 = VISIBLE: the process is not yet ranked as the top app.
        assertFalse(isForegroundForFullScreenAd(interactive = true, keyguardLocked = false, importance = 125))
        assertFalse(isForegroundForFullScreenAd(interactive = true, keyguardLocked = false, importance = 200))
    }

    @Test
    fun `a process missing from the running list is not foreground`() {
        assertFalse(isForegroundForFullScreenAd(interactive = true, keyguardLocked = false, importance = null))
    }
}
