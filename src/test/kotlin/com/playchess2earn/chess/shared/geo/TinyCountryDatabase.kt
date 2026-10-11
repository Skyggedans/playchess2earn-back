package com.playchess2earn.chess.shared.geo

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.time.Instant

/**
 * A one-node MaxMind DB in the GeoLite2-Country shape: every address whose
 * first bit is set -- [ADDRESS] among them -- is in one country, the rest in
 * none. Built here because a real GeoLite2 file may not be committed. The
 * format: https://maxmind.github.io/MaxMind-DB/.
 */
object TinyCountryDatabase {
    /** An address the database places in its country. */
    const val ADDRESS = "203.0.113.7"

    /**
     * Writes the database for [isoCode], built at [builtAt], to [file] the way
     * the `geoipupdate` sidecar does: whole, then renamed over the old one.
     * Its modification time is [builtAt], so two versions never share one.
     */
    fun write(
        file: Path,
        isoCode: String,
        builtAt: Instant,
    ) {
        val bytes = ByteArrayOutputStream()

        // The search tree: node 0, 24-bit records. Bit 0 leads to no data
        // (the node count), bit 1 to the data section's first record.
        bytes.write(uint24(NODE_COUNT))
        bytes.write(uint24(NODE_COUNT + DATA_SEPARATOR + 0))
        bytes.write(ByteArray(DATA_SEPARATOR))

        // The data section: {"country": {"iso_code": isoCode}}.
        bytes.write(map(1))
        bytes.write(string("country"))
        bytes.write(map(1))
        bytes.write(string("iso_code"))
        bytes.write(string(isoCode))

        bytes.write(byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0xEF.toByte()))
        bytes.write("MaxMind.com".toByteArray())
        bytes.write(map(9))
        bytes.write(string("binary_format_major_version"))
        bytes.write(uint16(2))
        bytes.write(string("binary_format_minor_version"))
        bytes.write(uint16(0))
        bytes.write(string("build_epoch"))
        bytes.write(uint64(builtAt.epochSecond))
        bytes.write(string("database_type"))
        bytes.write(string("GeoLite2-Country"))
        bytes.write(string("description"))
        bytes.write(map(1))
        bytes.write(string("en"))
        bytes.write(string("A test database"))
        bytes.write(string("ip_version"))
        bytes.write(uint16(4))
        bytes.write(string("languages"))
        bytes.write(byteArrayOf(0x01, (ARRAY - EXTENDED).toByte()))
        bytes.write(string("en"))
        bytes.write(string("node_count"))
        bytes.write(byteArrayOf((UINT32 shl 5 or 1).toByte(), NODE_COUNT.toByte()))
        bytes.write(string("record_size"))
        bytes.write(uint16(24))

        val staged = file.resolveSibling("${file.fileName}.download")

        Files.write(staged, bytes.toByteArray())
        Files.setLastModifiedTime(staged, FileTime.from(builtAt))
        Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun uint24(value: Int) = byteArrayOf((value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

    private fun map(entries: Int) = byteArrayOf((MAP shl 5 or entries).toByte())

    private fun string(text: String): ByteArray {
        val utf8 = text.toByteArray()

        check(utf8.size < 29) { "a short string only: $text" }

        return byteArrayOf((UTF8 shl 5 or utf8.size).toByte()) + utf8
    }

    private fun uint16(value: Int) = byteArrayOf((UINT16 shl 5 or 2).toByte(), (value shr 8).toByte(), value.toByte())

    private fun uint64(value: Long) = byteArrayOf(0x08, (UINT64 - EXTENDED).toByte()) + ByteArray(8) { (value shr (56 - 8 * it)).toByte() }

    private const val NODE_COUNT = 1
    private const val DATA_SEPARATOR = 16

    // Data field types.
    private const val UTF8 = 2
    private const val UINT16 = 5
    private const val UINT32 = 6
    private const val MAP = 7
    private const val EXTENDED = 7
    private const val UINT64 = 9
    private const val ARRAY = 11
}
