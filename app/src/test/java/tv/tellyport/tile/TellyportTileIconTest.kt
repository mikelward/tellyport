package tv.tellyport.tile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.tellyport.R

/** The one-color icon keeps the launcher icon's look: a screen coming out of an upright portal. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class TellyportTileIconTest {

    @Test
    fun portalPassesInFrontOfTheScreenOnTheLeftAndBehindItOnTheRight() {
        val icon = render()

        // Across the middle: the screen's left end, the portal's near edge, then the screen again,
        // each set apart by a gap.
        assertEquals(
            "screen, gap, portal, gap, screen, play button, screen",
            listOf(true, false, true, false, true, false, true),
            runs(icon, y = 12f)
        )
        // Above the screen: only the portal's two edges.
        assertEquals("portal edges", listOf(true, false, true), runs(icon, y = 5f))
    }

    /** Which stretches of the row at [y] are drawn, left to right, ignoring the empty margins. */
    private fun runs(icon: Bitmap, y: Float): List<Boolean> =
        (0 until icon.width)
            .map { Color.alpha(icon.getPixel(it, (y * SCALE).toInt())) > 127 }
            .dropWhile { !it }
            .dropLastWhile { !it }
            .fold(emptyList()) { runs, drawn -> if (runs.lastOrNull() == drawn) runs else runs + drawn }

    private fun render(): Bitmap {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val size = 24 * SCALE
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        checkNotNull(context.getDrawable(R.drawable.ic_notification_tellyport)).run {
            setBounds(0, 0, size, size)
            draw(Canvas(bitmap))
        }
        return bitmap
    }

    private companion object {
        /** Pixels per unit of the icon's 24-unit grid. */
        const val SCALE = 10
    }
}
