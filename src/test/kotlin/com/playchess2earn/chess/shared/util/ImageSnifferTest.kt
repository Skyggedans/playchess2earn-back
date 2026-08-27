package com.playchess2earn.chess.shared.util

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.imageio.ImageIO

/**
 * Reading an upload's header without trusting it, and without decoding it.
 *
 * Both halves are load-bearing on the two endpoints that write to a public
 * bucket. The magic-byte half stops a file lying about its type; the dimension
 * half stops a file that is honest about its type and ruinous about its size.
 */
class ImageSnifferTest {
    private fun png(
        width: Int = 64,
        height: Int = 64,
    ): ByteArray {
        val out = ByteArrayOutputStream()

        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out)

        return out.toByteArray()
    }

    /**
     * A PNG header that claims a size nothing could hold, over a body that is
     * not worth decoding — the shape of a decompression bomb, minus the payload
     * that would make running this test expensive.
     */
    private fun pngClaiming(
        width: Int,
        height: Int,
    ): ByteArray {
        val ihdr =
            ByteArrayOutputStream()
                .apply {
                    write("IHDR".toByteArray(Charsets.US_ASCII))

                    for (value in listOf(width, height)) {
                        write(value ushr 24)
                        write(value ushr 16 and 0xFF)
                        write(value ushr 8 and 0xFF)
                        write(value and 0xFF)
                    }

                    write(8) // bit depth
                    write(6) // truecolour with alpha
                    write(0) // deflate
                    write(0) // adaptive filtering
                    write(0) // no interlace
                }.toByteArray()

        val crc = CRC32().apply { update(ihdr) }.value

        return ByteArrayOutputStream()
            .apply {
                write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
                write(byteArrayOf(0, 0, 0, 13)) // IHDR is always thirteen bytes
                write(ihdr)
                write(byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()))
            }.toByteArray()
    }

    @Test
    fun `a png is measured from its header`() {
        assertThat(ImageSniffer.dimensions(png(width = 120, height = 40))).isEqualTo(120 to 40)
    }

    @Test
    fun `a header claiming an impossible size is measured, not allocated`() {
        // The whole point. `ImageIO.read` would decode this into roughly forty
        // gigabytes before anyone could look at the numbers; reading the header
        // answers in microseconds and lets the caller refuse it.
        assertThat(ImageSniffer.dimensions(pngClaiming(100_000, 100_000))).isEqualTo(100_000 to 100_000)
    }

    @Test
    fun `bytes no reader recognises measure to nothing`() {
        assertThat(ImageSniffer.dimensions("<html><body>hello</body></html>".toByteArray())).isNull()
    }

    @Test
    fun `a webp measures to nothing, because this jvm cannot read one`() {
        // Not a curiosity: it is why WebP is no longer offered by either upload
        // endpoint. The JDK ships no WebP reader, so a genuine WebP passed the
        // magic-byte check and was then refused as unreadable — a format both
        // services advertised and neither could ever accept.
        val webp =
            ByteArrayOutputStream()
                .apply {
                    write("RIFF".toByteArray(Charsets.US_ASCII))
                    write(byteArrayOf(0x1A, 0, 0, 0))
                    write("WEBPVP8L".toByteArray(Charsets.US_ASCII))
                    write(ByteArray(14))
                }.toByteArray()

        assertThat(ImageSniffer.looksLike("image/webp", webp)).isTrue()
        assertThat(ImageSniffer.dimensions(webp)).isNull()
    }

    @Test
    fun `a truncated header measures to nothing rather than throwing`() {
        // A real PNG signature over a header that stops halfway: the reader
        // throws rather than returning null, and unguarded that is a 500 where
        // the caller wants to answer 400.
        val truncated = png().copyOfRange(0, 20)

        assertThat(ImageSniffer.dimensions(truncated)).isNull()
    }

    @Test
    fun `a file that lies about its type does not pass the signature check`() {
        assertThat(ImageSniffer.looksLike("image/png", "<html><body>hello</body></html>".toByteArray())).isFalse()
        assertThat(ImageSniffer.looksLike("image/png", png())).isTrue()
    }
}
