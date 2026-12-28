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

    @Test
    fun showProgress_staysVisiblePastInfoDurationAndUpdatesInPlaceUntilDismissed() {
        val context = RuntimeEnvironment.getApplication()
        val fakeWm = FakeWindowManager()
        val fallbackToasts = mutableListOf<String>()
        val controller = TvOverlayBannerController(
            context = context,
            mainHandler = Handler(Looper.getMainLooper()),
            windowManagerProvider = { fakeWm },
            fallbackToast = { fallbackToasts.add(it) }
        )

        controller.showProgress("Connecting to London...")
        assertEquals(1, fakeWm.addedViews.size)
        val (view, _) = fakeWm.addedViews.single()
        assertEquals("Connecting to London...", bannerMessageText(view))
        assertTrue(fallbackToasts.isEmpty())

        // Stays up far past the 3.5 s timed-banner duration during a long VPN wait.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertTrue(fakeWm.removedViews.isEmpty())

        // Subsequent steps update the same window in-place and remain persistent.
        controller.showProgress("Waiting for WireGuard… 45 s left")
        assertEquals(1, fakeWm.addedViews.size)
        assertEquals("Waiting for WireGuard… 45 s left", bannerMessageText(view))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertTrue(fakeWm.removedViews.isEmpty())

        controller.dismissProgress()
        assertEquals(listOf(view), fakeWm.removedViews)
    }

    @Test
    fun showProgress_fallsBackToAtMostOneToastPerWaitWhenOverlayUnavailable() {
        val context = RuntimeEnvironment.getApplication()
        val fakeWm = FakeWindowManager(failAddView = true)
        val fallbackToasts = mutableListOf<String>()
        val controller = TvOverlayBannerController(
            context = context,
            mainHandler = Handler(Looper.getMainLooper()),
            windowManagerProvider = { fakeWm },
            fallbackToast = { fallbackToasts.add(it) }
        )

        controller.showProgress("Connecting to London...")
        controller.showProgress("Waiting for WireGuard… 29 s left")
        controller.showProgress("Waiting for WireGuard… 28 s left")
        controller.showProgress("Checking the VPN's country…")
        assertEquals(listOf("Connecting to London..."), fallbackToasts)

        // A final warning still shows a fallback toast so the user sees why the switch failed.
        controller.show("WireGuard didn't connect in time", isWarning = true)
        assertEquals(
            listOf("Connecting to London...", "WireGuard didn't connect in time"),
            fallbackToasts
        )

        // A later wait after dismissProgress gets its own single fallback toast again.
        controller.dismissProgress()
        controller.showProgress("Connecting to Sydney...")
        controller.showProgress("Waiting for WireGuard… 15 s left")
        assertEquals(
            listOf(
                "Connecting to London...",
                "WireGuard didn't connect in time",
                "Connecting to Sydney..."
            ),
            fallbackToasts
        )
    }

    @Test
    fun dismissProgress_leavesTimedWarningBannerIntact() {
        val context = RuntimeEnvironment.getApplication()
        val fakeWm = FakeWindowManager()
        val controller = TvOverlayBannerController(
            context = context,
            mainHandler = Handler(Looper.getMainLooper()),
            windowManagerProvider = { fakeWm },
            fallbackToast = {}
        )

        controller.showProgress("Connecting to London...")
        val (view, _) = fakeWm.addedViews.single()
        controller.show("VPN timed out", isWarning = true, durationMs = 5_500L)
        controller.dismissProgress()

        assertTrue(fakeWm.removedViews.isEmpty())
        assertEquals("VPN timed out", bannerMessageText(view))

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_500L))
        assertEquals(listOf(view), fakeWm.removedViews)
    }

    @Test
    fun showProgress_cancelsPendingTimedDismiss() {
        val context = RuntimeEnvironment.getApplication()
        val fakeWm = FakeWindowManager()
        val controller = TvOverlayBannerController(
            context = context,
            mainHandler = Handler(Looper.getMainLooper()),
            windowManagerProvider = { fakeWm },
            fallbackToast = {}
        )

        controller.show("Already connected to London", isWarning = false, durationMs = 2_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000L))
        controller.showProgress("Connecting to New York...")
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))

        assertTrue(fakeWm.removedViews.isEmpty())
        assertEquals(1, fakeWm.addedViews.size)
        assertEquals("Connecting to New York...", bannerMessageText(fakeWm.addedViews.single().first))
    }

    private fun bannerMessageText(root: View): String {
        val group = root as ViewGroup
        val lastTextView = (group.childCount - 1 downTo 0)
            .map { group.getChildAt(it) }
            .filterIsInstance<android.widget.TextView>()
            .first()
        return lastTextView.text.toString()
    }
}
