package tv.streamhub.feature.companion

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrMatrixGeneratorTest {

    @Test
    fun `generates square qr matrix with 2-module quiet zone that decodes back to exact url`() {
        val url = "http://192.168.1.42:8765/?pin=482915"
        val matrix = QrMatrixGenerator.generate(url)

        assertEquals(2, QrMatrixGenerator.QUIET_ZONE_MODULES)
        assertTrue("Expected positive QR matrix size", matrix.size >= 25)
        assertEquals(matrix.size * matrix.size, matrix.modules.size)

        // Outer 2-module quiet zone border must remain completely light (false)
        for (i in 0 until matrix.size) {
            assertFalse(matrix.isDark(i, 0))
            assertFalse(matrix.isDark(i, 1))
            assertFalse(matrix.isDark(i, matrix.size - 1))
            assertFalse(matrix.isDark(i, matrix.size - 2))
            assertFalse(matrix.isDark(0, i))
            assertFalse(matrix.isDark(1, i))
            assertFalse(matrix.isDark(matrix.size - 1, i))
            assertFalse(matrix.isDark(matrix.size - 2, i))
        }

        val scale = 8
        val pixelSize = matrix.size * scale
        val argbPixels = IntArray(pixelSize * pixelSize) { index ->
            val px = (index % pixelSize) / scale
            val py = (index / pixelSize) / scale
            if (matrix.isDark(px, py)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val source = RGBLuminanceSource(pixelSize, pixelSize, argbPixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        val decoded = QRCodeReader().decode(bitmap)

        assertEquals(url, decoded.text)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects blank content`() {
        QrMatrixGenerator.generate("   ")
    }
}
