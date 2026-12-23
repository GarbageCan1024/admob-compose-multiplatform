package dev.avinya.ads.nativead.rendering

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import com.google.android.gms.ads.nativead.AdChoicesView
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import dev.avinya.ads.nativead.layout.AdLayout
import dev.avinya.ads.nativead.layout.AdModifier
import dev.avinya.ads.nativead.layout.adLayout
import dev.avinya.ads.ui.AndroidAdHost
import dev.avinya.ads.ui.releaseAndroidNativeAdHost
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "xhdpi")
class AndroidNativeAdRegistrationTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private val activity = controller.get()
    private val main = shadowOf(Looper.getMainLooper())
    private val horizontal = adLayout {
        row(AdModifier.fillMaxWidth()) {
            media(AdModifier.size(150.dp, 120.dp).clipRounded(10.dp))
            adChoices(AdModifier.size(24.dp))
        }
    }

    @AfterTest
    fun tearDown() {
        controller.pause().stop().destroy()
        main.idleFor(Duration.ofMillis(120))
    }

    @Test
    fun `horizontal media and choices have bounds after every lazy item mount`() {
        checkLazyMounts(horizontal)
    }

    @Test
    fun `vertical media and choices have bounds after every lazy item mount`() {
        checkLazyMounts(adLayout {
            column(AdModifier.fillMaxWidth()) {
                media(AdModifier.fillMaxWidth().height(120.dp).clipRounded(10.dp))
                adChoices(AdModifier.size(24.dp))
            }
        })
    }

    private fun checkLazyMounts(layout: AdLayout) {
        var generation by mutableIntStateOf(0)
        val images = mutableListOf<View>()
        val choices = mutableListOf<View>()
        val renderer = AndroidNativeAdLayoutRenderer(activity, mock(NativeAd::class.java), registerAd = { root, _ ->
            // Play services adds these children synchronously when setNativeAd is called.
            val media = root.descendants.filterIsInstance<MediaView>().single()
            val badge = root.descendants.filterIsInstance<AdChoicesView>().single()
            images += ImageView(activity).also { media.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            choices += View(activity).also { badge.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        })
        activity.setContent {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    // The feed creates and replaces its host while measuring the item.
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        key(maxWidth, generation) {
                            AndroidAdHost(
                                factory = { renderer.render(layout) },
                                onRelease = ::releaseAndroidNativeAdHost,
                                modifier = Modifier.fillMaxWidth().wrapContentHeight(unbounded = true),
                            )
                        }
                    }
                }
            }
        }
        val decor = activity.window.decorView
        val canvas by lazy { Canvas(Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)) }
        repeat(3) { mount ->
            generation = mount
            repeat(6) {
                main.idleFor(Duration.ofMillis(20))
                decor.draw(canvas)
            }
            assertEquals(mount + 1, images.size)
            assertTrue(images.last().width > 0 && images.last().height > 0, "empty image on mount $mount")
            assertTrue(choices.last().width > 0 && choices.last().height > 0, "empty AdChoices on mount $mount")
        }
    }

    @Test
    fun `bounds are checked when binding and a later contained layout can register`() {
        var count = 0
        val host = AndroidNativeAdLayoutRenderer(activity, mock(NativeAd::class.java),
            registerAd = { _, _ -> count++ }).render(horizontal)
        activity.setContentView(host)
        sizeHost(host)
        val media = host.descendants.filterIsInstance<MediaView>().single()
        media.translationX = host.width.toFloat()
        main.idle()
        assertEquals(0, count)
        media.translationX = 0f
        host.requestLayout()
        sizeHost(host)
        main.idle()
        assertEquals(1, count)
    }

    @Test
    fun `replacing the content before registration binds only the latest ad once`() {
        val registered = mutableListOf<NativeAd>()
        val host = NativeAdView(activity)
        activity.setContentView(host)
        val latest = mock(NativeAd::class.java)
        for (ad in listOf(mock(NativeAd::class.java), latest)) {
            AndroidNativeAdLayoutRenderer(activity, ad, registerAd = { _, bound -> registered += bound })
                .renderInto(host, horizontal)
            sizeHost(host)
        }
        assertTrue(registered.isEmpty())
        main.idle()
        sizeHost(host)
        main.idle()
        assertEquals(listOf(latest), registered)
    }

    @Test
    fun `a detached host waits for reattachment and a released host never registers`() {
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        var count = 0
        val renderer = AndroidNativeAdLayoutRenderer(activity, mock(NativeAd::class.java),
            registerAd = { _, _ -> count++ })
        val host = renderer.render(horizontal)
        parent.addView(host)
        sizeHost(host)
        parent.removeView(host)
        main.idle()
        assertEquals(0, count)
        parent.addView(host)
        sizeHost(host)
        main.idle()
        assertEquals(1, count)

        val released = renderer.render(horizontal)
        parent.addView(released)
        sizeHost(released)
        releaseAndroidNativeAdHost(released)
        main.idle()
        assertEquals(1, count)
    }

    private fun sizeHost(host: NativeAdView) {
        val width = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        host.measure(width, height)
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)
    }
}
