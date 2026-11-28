package tv.tellyport.ui.components

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeEncoderTest {

    @Test
    fun encode_blankReturnsNull() {
        assertNull(QrCodeEncoder.encode(""))
        assertNull(QrCodeEncoder.encode("   "))
    }

    @Test
    fun encode_tailscaleLoginUrlRoundTripsThroughQrDecoder() {
        val url = "https://login.tailscale.com/a/0123456789abcdef"
        val matrix = QrCodeEncoder.encode(url)
        assertNotNull(matrix)
        matrix!!
        assertTrue("Expected standard QR dimension >= 21, got ${matrix.size}", matrix.size >= 21)

        // Render with a 4-module white quiet zone and 4px per module, then decode via ZXing.
        val quiet = 4
        val scale = 4
        val dim = (matrix.size + quiet * 2) * scale
        val pixels = IntArray(dim * dim) { 0xFFFFFFFF.toInt() }
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix[x, y]) continue
                val startY = (y + quiet) * scale
                val startX = (x + quiet) * scale
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        pixels[(startY + dy) * dim + (startX + dx)] = 0xFF000000.toInt()
                    }
                }
            }
        }

        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(dim, dim, pixels)))
        val decoded = QRCodeReader().decode(bitmap)
        assertEquals(url, decoded.text)
    }
}
