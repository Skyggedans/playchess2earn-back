package com.playchess2earn.chess.crypto.util

import java.security.MessageDigest


/**
 * Base58 and Base58Check, used to form and parse Tron addresses. Written in the
 * project (a handful of methods) rather than pulling in bitcoinj (2+ MB) for one
 * codec. Base58Check appends a 4-byte double-SHA-256 checksum before encoding —
 * the Bitcoin/Tron standard.
 */
object CryptoBase58 {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    private val INDEXES = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { i, c -> table[c.code] = i }
    }

    fun encode(input: ByteArray): String {
        if (input.isEmpty()) return ""

        val bytes = input.copyOf()
        var zeros = 0
        while (zeros < bytes.size && bytes[zeros].toInt() == 0) zeros++

        val encoded = CharArray(bytes.size * 2)
        var outputStart = encoded.size
        var inputStart = zeros

        while (inputStart < bytes.size) {
            encoded[--outputStart] = ALPHABET[divmod(bytes, inputStart, 256, 58)]

            if (bytes[inputStart].toInt() == 0) inputStart++
        }

        while (outputStart < encoded.size && encoded[outputStart] == ALPHABET[0]) outputStart++
        while (--zeros >= 0) encoded[--outputStart] = ALPHABET[0]

        return String(encoded, outputStart, encoded.size - outputStart)
    }

    fun decode(input: String): ByteArray {
        if (input.isEmpty()) return ByteArray(0)

        val input58 = ByteArray(input.length)
        input.forEachIndexed { i, c ->
            val digit = if (c.code < 128) INDEXES[c.code] else -1
            require(digit >= 0) { "Invalid Base58 character '$c'" }
            input58[i] = digit.toByte()
        }

        var zeros = 0
        while (zeros < input58.size && input58[zeros].toInt() == 0) zeros++

        val decoded = ByteArray(input.length)
        var outputStart = decoded.size
        var inputStart = zeros

        while (inputStart < input58.size) {
            decoded[--outputStart] = divmod(input58, inputStart, 58, 256).toByte()

            if (input58[inputStart].toInt() == 0) inputStart++
        }

        while (outputStart < decoded.size && decoded[outputStart].toInt() == 0) outputStart++

        return decoded.copyOfRange(outputStart - zeros, decoded.size)
    }

    /** Base58Check: encode(payload ‖ first-4-bytes(SHA256(SHA256(payload)))). */
    fun encodeChecked(payload: ByteArray): String = encode(payload + checksum(payload))

    /** Inverse of [encodeChecked]; throws if the 4-byte checksum does not match. */
    fun decodeChecked(input: String): ByteArray {
        val full = decode(input)
        require(full.size >= 4) { "Input too short for Base58Check" }

        val payload = full.copyOfRange(0, full.size - 4)
        val actual = full.copyOfRange(full.size - 4, full.size)

        require(actual.contentEquals(checksum(payload))) { "Base58Check checksum mismatch" }

        return payload
    }

    private fun checksum(payload: ByteArray): ByteArray {
        val sha256 = MessageDigest.getInstance("SHA-256")

        return sha256.digest(sha256.digest(payload)).copyOf(4)
    }

    /**
     * Divides [number] (a big-endian base-[base] number, from index [firstDigit])
     * by [divisor] in place and returns the remainder. Used by both encode
     * (base 256 → 58) and decode (base 58 → 256).
     */
    private fun divmod(number: ByteArray, firstDigit: Int, base: Int, divisor: Int): Int {
        var remainder = 0

        for (i in firstDigit until number.size) {
            val digit = number[i].toInt() and 0xFF
            val temp = remainder * base + digit
            number[i] = (temp / divisor).toByte()
            remainder = temp % divisor
        }

        return remainder
    }
}
