package tv.tellyport.ui

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

@Composable
internal fun AppIconOrMonogram(
    packageName: String,
    label: String,
    isInstalled: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appIcon by produceState<ImageBitmap?>(initialValue = null, packageName, isInstalled) {
        value = if (isInstalled) {
            withContext(Dispatchers.IO) { loadAppIconBitmap(context, packageName) }
        } else {
            null
        }
    }

    if (appIcon != null) {
        Image(
            bitmap = appIcon!!,
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(12.dp))
        )
    } else {
        val initials = remember(label, packageName) {
            val source = label.trim().ifEmpty { packageName }
            source.split(Regex("[\\s._-]+"))
                .filter { it.isNotEmpty() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }
                .ifEmpty { "?" }
        }
        val accentPalette = listOf(
            Color(0xFF1E3A5F),
            Color(0xFF28355E),
            Color(0xFF1D4347),
            Color(0xFF3E2C59),
            Color(0xFF423526)
        )
        val containerColor = accentPalette[(packageName.hashCode() and Int.MAX_VALUE) % accentPalette.size]

        Box(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(containerColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initials,
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

internal fun loadAppIconBitmap(context: Context, packageName: String): ImageBitmap? {
    return try {
        val rawDrawable = context.packageManager.getApplicationIcon(packageName)
        val drawable = rawDrawable.constantState?.newDrawable()?.mutate() ?: rawDrawable
        val sizePx = 96
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bitmap.asImageBitmap()
    } catch (ex: Throwable) {
        // Fall back to the monogram badge when an app icon cannot be loaded or rendered.
        TellyportLog.event("apps: Failed to load app icon bitmap: %s", safe(ex.javaClass.simpleName))
        null
    }
}
