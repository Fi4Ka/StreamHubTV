package tv.streamhub.feature.companion

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrMatrixGeneratorTest {

    @Test
    fun `generates square qr matrix that decodes back to exact url`() {
        val url = "http://192.168.1.42:8765/?pin=4829"
        val matrix = QrMatrixGenerator.generate(url)

        assertTrue("Expected positive QR matrix size", matrix.size >= 21)
        assertEquals(matrix.size * matrix.size, matrix.modules.size)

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
