package tv.streamhub.feature.companion

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Generates a pure boolean [QrCodeMatrix] using ZXing core (Apache-2.0, zero GMS dependencies).
 */
object QrMatrixGenerator {
    internal const val QUIET_ZONE_MODULES = 2

    fun generate(content: String): QrCodeMatrix {
        require(content.isNotBlank()) { "QR content must not be blank" }
        val hints = mapOf(
            EncodeHintType.MARGIN to QUIET_ZONE_MODULES,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to Charsets.UTF_8.name(),
        )
        val bitMatrix = QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            0,
            0,
            hints,
        )
        val size = bitMatrix.width
        val modules = BooleanArray(size * size) { index ->
            val x = index % size
            val y = index / size
            bitMatrix.get(x, y)
        }
        return QrCodeMatrix(size = size, modules = modules)
    }
}
