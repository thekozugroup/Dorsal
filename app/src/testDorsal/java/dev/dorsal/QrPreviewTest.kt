package dev.dorsal

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrPreviewTest {
    @Test fun previewRetainsExactPayloadAndQuietZoneUpToCapacity() {
        for (text in listOf("Check in at 3", "https://example.org/meet?A=b&a=B#Ticket", "Xy4=".repeat(32))) {
            val matrix = qrMatrix(text)
            assertEquals(matrix.width, matrix.height)
            val content = matrix.enclosingRectangle
            assertEquals(4, content[0])
            assertEquals(4, content[1])
            assertEquals(matrix.width - 8, content[2])
            val scale = 188 / matrix.width
            assertTrue(scale >= 3)
            val edge = matrix.width * scale
            val pixels = IntArray(edge * edge) { i ->
                if (matrix[i % edge / scale, i / edge / scale]) 0xff000000.toInt() else -1
            }
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(edge, edge, pixels)))
            val scanned = QRCodeReader().decode(bitmap).text
            assertEquals(text, scanned)
            assertEquals(text, CardFiles.qr(text).substringAfter("Message: ").trimEnd())
        }
    }
}
