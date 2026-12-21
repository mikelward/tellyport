package tv.tellyport.ui.components

import tv.tellyport.R
import androidx.compose.ui.res.stringResource
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/**
 * Immutable square QR code module grid generated on-device.
 */
class QrCodeMatrix(
    val size: Int,
    private val modules: BooleanArray
) {
    init {
        require(size > 0 && modules.size == size * size) {
            "Invalid QR matrix dimensions: size=$size modules=${modules.size}"
        }
    }

    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

object QrCodeEncoder {
    private const val TAG = "QrCodeEncoder"

    fun encode(content: String): QrCodeMatrix? {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
            val qr = Encoder.encode(trimmed, ErrorCorrectionLevel.M, hints)
            val matrix = qr.matrix ?: return null
            val size = matrix.width
            if (size <= 0 || size != matrix.height) return null
            val modules = BooleanArray(size * size)
            for (y in 0 until size) {
                for (x in 0 until size) {
                    modules[y * size + x] = matrix.get(x, y).toInt() != 0
                }
            }
            QrCodeMatrix(size = size, modules = modules)
        } catch (ex: Exception) {
            // Never log the encoded URL/content (could contain one-time login tokens).
            Log.w(TAG, "Failed to encode QR code matrix", ex)
            null
        }
    }
}

/**
 * Renders a high-contrast, TV-scannable QR code on a white quiet-zone card using Compose [Canvas].
 */
@Composable
fun QrCodeCard(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 180.dp,
    qrDescription: String? = null
) {
    val matrix = remember(content) { QrCodeEncoder.encode(content) } ?: return
    val description = qrDescription ?: stringResource(R.string.tailscale_sign_in_qr_code)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(12.dp)
            .semantics { contentDescription = description }
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val cellSize = this.size.width / matrix.size
            // Slight overlap prevents sub-pixel hairline gaps on scaled TV displays.
            val drawSize = Size(cellSize + 0.5f, cellSize + 0.5f)
            for (y in 0 until matrix.size) {
                for (x in 0 until matrix.size) {
                    if (matrix[x, y]) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(x * cellSize, y * cellSize),
                            size = drawSize
                        )
                    }
                }
            }
        }
    }
}
