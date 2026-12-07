package app.mcorg.storage

import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FileKindTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)
    private fun gzip(b: ByteArray) =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(b) } }.toByteArray()

    @Test
    fun `images are told apart by their first bytes`() {
        assertEquals("image/png", FileKind.IMAGE.detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0)))
        assertEquals("image/jpeg", FileKind.IMAGE.detect(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/webp", FileKind.IMAGE.detect(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBPVP8 ")))
    }

    @Test
    fun `what is not on the allowlist is no image`() {
        assertNull(FileKind.IMAGE.detect(ascii("GIF89a")))
        assertNull(FileKind.IMAGE.detect(ascii("<svg xmlns=\"http://www.w3.org/2000/svg\"/>")))
        // RIFF is also WAV and AVI.
        assertNull(FileKind.IMAGE.detect(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WAVE")))
        assertNull(FileKind.IMAGE.detect(bytes(0x89, 0x50)))
        assertNull(FileKind.IMAGE.detect(ByteArray(0)))
    }

    @Test
    fun `a litematic is gzip whose content starts with a compound tag`() {
        assertEquals("application/octet-stream", FileKind.LITEMATIC.detect(gzip(bytes(0x0A, 0, 0, 0))))
        assertNull(FileKind.LITEMATIC.detect(gzip(bytes(0x08, 0, 0))))
        assertNull(FileKind.LITEMATIC.detect(bytes(0x1F, 0x8B, 0, 0))) // a gzip header and nothing after
        assertNull(FileKind.LITEMATIC.detect(bytes(0x0A, 0, 0, 0))) // NBT, but not compressed
    }
}
