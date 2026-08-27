package com.playchess2earn.chess.shared.util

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
}
