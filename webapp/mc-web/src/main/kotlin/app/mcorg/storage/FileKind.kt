package app.mcorg.storage

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * What a stored file is, which decides how large it may be and which bytes it must start with.
 *
 * The type is read from the bytes and never from the upload's declared `Content-Type` or file
 * name: both come from the client. [detect] returns the content type that is stored and later
 * served, so a file only ever reaches a browser under a type its own bytes proved.
 */
enum class FileKind(val maxBytes: Long) {
    /** A design's picture (MCO-441). PNG, JPEG or WebP; a screenshot is well under this. */
    IMAGE(maxBytes = 5L * 1024 * 1024) {
        override fun detect(bytes: ByteArray): String? = when {
            bytes.startsWith(PNG) -> "image/png"
            bytes.startsWith(JPEG) -> "image/jpeg"
            bytes.size >= 12 && bytes.startsWith(RIFF) && bytes.copyOfRange(8, 12).contentEquals(WEBP) -> "image/webp"
            else -> null
        }
    },

    /**
     * A Litematica schematic (MCO-455): gzipped NBT whose root is a compound tag. Only the first
     * decompressed byte is read here, so a gzip bomb costs nothing at this step. The cap matches
     * the schematic upload routes' (`MAX_SCHEMATIC_UPLOAD_BYTES`).
     *
     * This is a shape check, not proof: a vanilla structure `.nbt` or a Sponge `.schem` passes it
     * too. A caller storing a schematic stores only bytes `LitematicaReader` has already parsed,
     * which every import path does anyway before it has anything to show.
     */
    LITEMATIC(maxBytes = 8L * 1024 * 1024) {
        override fun detect(bytes: ByteArray): String? {
            if (!bytes.startsWith(GZIP)) return null
            val first = try {
                GZIPInputStream(ByteArrayInputStream(bytes)).use { it.read() }
            } catch (_: IOException) {
                return null
            }
            return if (first == NBT_COMPOUND) "application/octet-stream" else null
        }
    };

    /** The content type [bytes] prove they are, or null when they are not this kind. */
    abstract fun detect(bytes: ByteArray): String?

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val RIFF = "RIFF".toByteArray(Charsets.US_ASCII)
        val WEBP = "WEBP".toByteArray(Charsets.US_ASCII)
        val GZIP = byteArrayOf(0x1F, 0x8B.toByte())
        const val NBT_COMPOUND = 0x0A

        fun ByteArray.startsWith(prefix: ByteArray): Boolean =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    }
}
