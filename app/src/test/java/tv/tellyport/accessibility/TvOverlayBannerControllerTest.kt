package tv.tellyport.accessibility

import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvOverlayBannerControllerTest {

    private class FakeWindowManager(
        private val failAddView: Boolean = false
    ) : WindowManager {
        val addedViews = mutableListOf<Pair<View, WindowManager.LayoutParams>>()
        val removedViews = mutableListOf<View>()

        override fun addView(view: View, params: ViewGroup.LayoutParams) {
            if (failAddView) throw WindowManager.BadTokenException("no token")
            addedViews.add(view to (params as WindowManager.LayoutParams))
        }

        override fun updateViewLayout(view: View, params: ViewGroup.LayoutParams) {}
        override fun removeView(view: View) { removedViews.add(view) }
        override fun removeViewImmediate(view: View) { removedViews.add(view) }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getDefaultDisplay(): Display {
            throw UnsupportedOperationException("not used")
        }
    }

    @Test
    fun show_attachesNonFocusableAccessibilityOverlayAndUpdatesInPlace() {
        val context = RuntimeEnvironment.getApplication()
        val fakeWm = FakeWindowManager()
        val fallbackToasts = mutableListOf<String>()
        val controller = TvOverlayBannerController(
            context = context,
            mainHandler = Handler(Looper.getMainLooper()),
            windowManagerProvider = { fakeWm },
            fallbackToast = { fallbackToasts.add(it) }
        )

        controller.show("Switching to London...", isWarning = false, durationMs = 2_000L)
        assertEquals(1, fakeWm.addedViews.size)
        val (view, params) = fakeWm.addedViews.single()
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, params.type)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue(fallbackToasts.isEmpty())

        // Second show updates the attached banner in-place without adding a duplicate window.
        controller.show("VPN timed out", isWarning = true, durationMs = 3_000L)
        assertEquals(1, fakeWm.addedViews.size)
        assertTrue(fakeWm.removedViews.isEmpty())

        // Auto-dismisses after the rescheduled duration.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000L))
        assertEquals(listOf(view), fakeWm.removedViews)
    }

    @Test
    fun show_fallsBackToToastWhenOverlayCannotBeAttached() {
        val context = RuntimeEnvironment.getApplication()
        val fakeWm = FakeWindowManager(failAddView = true)
        val fallbackToasts = mutableListOf<String>()
        val controller = TvOverlayBannerController(
            context = context,
            mainHandler = Handler(Looper.getMainLooper()),
            windowManagerProvider = { fakeWm },
            fallbackToast = { fallbackToasts.add(it) }
        )

        controller.show("Switching to Sydney...", isWarning = false)
        assertEquals(listOf("Switching to Sydney..."), fallbackToasts)
        assertTrue(fakeWm.addedViews.isEmpty())
    }
}
