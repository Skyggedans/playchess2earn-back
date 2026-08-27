package com.playchess2earn.chess.shared.util

import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/**
 * Whether an upload's first bytes really are the image type it declares.
 *
 * A declared content type is a claim by the client and nothing more; this is the
 * cheap half of not believing it. The other half is decoding the image, which
 * every caller does next.
 *
 * Shared rather than copied: a second hand-written copy of a security check is
 * how the two versions come to disagree, and the one that is wrong is always the
 * one nobody remembered to update.
 */
object ImageSniffer {
    private const val HEADER_BYTES = 12

    fun looksLike(contentType: String, bytes: ByteArray): Boolean {
        if (bytes.size < HEADER_BYTES) return false

        fun at(index: Int): Int = bytes[index].toInt() and 0xFF

        return when (contentType) {
            "image/png" -> at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47
            "image/jpeg" -> at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF
            "image/webp" ->
                String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"

            else -> false
        }
    }

    /**
     * How big the image says it is, read from its header alone.
     *
     * The point is what this does NOT do. `ImageIO.read` decodes the whole
     * bitmap before anything can look at its dimensions, and a solid-colour
     * 100000x100000 PNG compresses to a few kilobytes — it walks through a size
     * cap and then asks the JVM for forty gigabytes. Reading `getWidth`/
     * `getHeight` off the reader parses the header and stops, so a caller can
     * refuse the thing before allocating anything at all.
     *
     * Null when no reader on this JVM recognises the bytes — which includes
     * every WebP, since the JDK ships no WebP reader.
     */
    fun dimensions(bytes: ByteArray): Pair<Int, Int>? =
        runCatching {
            val stream = ImageIO.createImageInputStream(ByteArrayInputStream(bytes)) ?: return null

            stream.use {
                val readers = ImageIO.getImageReaders(it)

                if (!readers.hasNext()) return@use null

                val reader = readers.next()

                try {
                    reader.input = it

                    reader.getWidth(0) to reader.getHeight(0)
                } finally {
                    reader.dispose()
                }
            }
            // Every failure is the same answer to the caller: these bytes are
            // not an image we can measure. A truncated header throws where a
            // wrong one returns null, and the difference is not one any caller
            // acts on — but left unguarded it is a 500 where a 400 belongs.
        }.getOrNull()
}
