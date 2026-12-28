package tv.tellyport.accessibility

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Displays a brief, non-focusable, non-touchable Google TV pill banner at the top-center
 * of the screen via [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] during zero-touch
 * region switching, falling back to [Toast] if the overlay cannot be attached.
 */
class TvOverlayBannerController(
    private val context: Context,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val windowManagerProvider: () -> WindowManager? = {
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    },
    private val fallbackToast: (String) -> Unit = { message ->
        Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
    }
) {
    private var attachedView: View? = null
    private var dotView: View? = null
    private var messageView: TextView? = null
    private var cardBackground: GradientDrawable? = null
    private var dismissRunnable: Runnable? = null
    private var isProgressBanner: Boolean = false
    private var progressFallbackToastShown: Boolean = false

    fun show(
        message: String,
        isWarning: Boolean = false,
        durationMs: Long = if (isWarning) WARNING_DURATION_MS else INFO_DURATION_MS
    ) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return

        runOnMain {
            cancelPendingDismiss()
            isProgressBanner = false
            progressFallbackToastShown = false
            val wm = windowManagerProvider()
            if (wm == null) {
                fallbackToast(trimmed)
                return@runOnMain
            }

            if (attachedView != null && messageView != null) {
                applyContent(trimmed, isWarning)
                scheduleDismiss(durationMs)
                return@runOnMain
            }

            val view = buildBannerView()
            applyContent(trimmed, isWarning)
            val params = buildLayoutParams()

            try {
                wm.addView(view, params)
                attachedView = view
                scheduleDismiss(durationMs)
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "banner: Unable to attach TV overlay banner; falling back to Toast")
                clearViewRefs()
                fallbackToast(trimmed)
            }
        }
    }

    /**
     * Shows or updates the overlay banner without auto-dismissing it, so long VPN waits keep the
     * current step visible until [dismissProgress], [dismiss], or a final timed [show] replaces it.
     * When the overlay cannot be attached, falls back to at most one [Toast] per wait.
     */
    fun showProgress(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return

        runOnMain {
            cancelPendingDismiss()
            if (attachedView != null && messageView != null) {
                isProgressBanner = true
                applyContent(trimmed, isWarning = false)
                return@runOnMain
            }
            if (progressFallbackToastShown) {
                return@runOnMain
            }

            val wm = windowManagerProvider()
            if (wm == null) {
                progressFallbackToastShown = true
                fallbackToast(trimmed)
                return@runOnMain
            }

            val view = buildBannerView()
            applyContent(trimmed, isWarning = false)
            val params = buildLayoutParams()

            try {
                wm.addView(view, params)
                attachedView = view
                isProgressBanner = true
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "banner: Unable to attach TV overlay banner; falling back to Toast")
                clearViewRefs()
                progressFallbackToastShown = true
                fallbackToast(trimmed)
            }
        }
    }

    /**
     * Dismisses the banner only if it is currently showing an in-progress step (leaving any final
     * timed banner, such as a warning, intact) and resets the single-toast fallback gate.
     */
    fun dismissProgress() {
        runOnMain {
            progressFallbackToastShown = false
            if (!isProgressBanner) return@runOnMain
            cancelPendingDismiss()
            removeAttachedView()
        }
    }

    fun dismiss() {
        runOnMain {
            progressFallbackToastShown = false
            cancelPendingDismiss()
            removeAttachedView()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == mainHandler.looper) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun scheduleDismiss(durationMs: Long) {
        val runnable = Runnable {
            dismissRunnable = null
            removeAttachedView()
        }
        dismissRunnable = runnable
        mainHandler.postDelayed(runnable, durationMs.coerceAtLeast(500L))
    }

    private fun cancelPendingDismiss() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
    }

    private fun removeAttachedView() {
        val view = attachedView ?: return
        val wm = windowManagerProvider()
        try {
            wm?.removeViewImmediate(view)
        } catch (ex: IllegalArgumentException) {
            // Expected if Android already detached the window during service teardown.
            TellyportLog.event("banner: TV overlay banner was already detached from WindowManager: %s", safe(ex.javaClass.simpleName))
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "banner: Failed to remove TV overlay banner")
        } finally {
            clearViewRefs()
        }
    }

    private fun clearViewRefs() {
        attachedView = null
        dotView = null
        messageView = null
        cardBackground = null
        isProgressBanner = false
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // 32dp top margin stays inside Android TV 5% overscan safe area.
            y = dp(32)
        }
    }

    private fun buildBannerView(): View {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(COLOR_SURFACE)
            setStroke(dp(1), COLOR_BORDER_INFO)
        }
        cardBackground = bg

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            elevation = dp(8).toFloat()
            setPadding(dp(20), dp(12), dp(22), dp(12))
        }

        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(10)
            }
        }
        dotView = dot

        val brand = TextView(context).apply {
            text = "Tellyport"
            setTextColor(COLOR_BRAND)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }

        val msg = TextView(context).apply {
            setTextColor(COLOR_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 2
        }
        messageView = msg

        container.addView(dot)
        container.addView(brand)
        container.addView(msg)
        return container
    }

    private fun applyContent(message: String, isWarning: Boolean) {
        val accent = if (isWarning) COLOR_ACCENT_WARNING else COLOR_ACCENT_INFO
        val border = if (isWarning) COLOR_BORDER_WARNING else COLOR_BORDER_INFO
        dotView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accent)
        }
        cardBackground?.setStroke(dp(1), border)
        messageView?.text = message
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    companion object {
        internal const val INFO_DURATION_MS = 3_500L
        internal const val WARNING_DURATION_MS = 5_500L

        private const val COLOR_SURFACE = 0xEE101726.toInt()
        private const val COLOR_TEXT = Color.WHITE
        private const val COLOR_BRAND = 0xFF94A3B8.toInt()
        private const val COLOR_ACCENT_INFO = 0xFF38BDF8.toInt()
        private const val COLOR_ACCENT_WARNING = 0xFFF59E0B.toInt()
        private const val COLOR_BORDER_INFO = 0x6638BDF8
        private const val COLOR_BORDER_WARNING = 0x88F59E0B.toInt()
    }
}
