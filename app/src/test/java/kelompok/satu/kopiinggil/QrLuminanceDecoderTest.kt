package kelompok.satu.kopiinggil

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrLuminanceDecoderTest {
    // Meniru bidang Y dari CameraX: QR di tengah frame 640x480 dengan padding per baris (rowStride > width).
    private fun frame(text: String, width: Int = 640, height: Int = 480, rowStride: Int = 704, invert: Boolean = false): ByteArray {
        val size = 300
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val dark: Byte = if (invert) 0xF0.toByte() else 0x10
        val light: Byte = if (invert) 0x10 else 0xF0.toByte()
        val data = ByteArray(rowStride * height) { light }
        val left = (width - size) / 2
        val top = (height - size) / 2
        for (y in 0 until size) for (x in 0 until size) {
            if (matrix.get(x, y)) data[(top + y) * rowStride + left + x] = dark
        }
        return data
    }

    @Test
    fun decodesQrWithRowPadding() {
        val text = "https://ngopi.app/meja/7f3c2a"
        assertEquals(text, QrLuminanceDecoder().decode(frame(text), 704, 640, 480))
    }

    @Test
    fun decodesInvertedQr() {
        assertEquals("MEJA-05", QrLuminanceDecoder().decode(frame("MEJA-05", invert = true), 704, 640, 480))
    }

    @Test
    fun emptyFrameReturnsNull() {
        assertNull(QrLuminanceDecoder().decode(ByteArray(704 * 480) { 0x80.toByte() }, 704, 640, 480))
    }

    @Test
    fun decoderIsReusableAcrossFrames() {
        val decoder = QrLuminanceDecoder()
        assertNull(decoder.decode(ByteArray(704 * 480), 704, 640, 480))
        assertEquals("MEJA-12", decoder.decode(frame("MEJA-12"), 704, 640, 480))
    }
}
