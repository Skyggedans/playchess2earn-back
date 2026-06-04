package com.playchess2earn.chess.util

import java.security.MessageDigest

/**
 * Base58 + Base58Check кодирование.
 *
 * Используется при формировании Tron-адресов: 21 байт raw-адреса (0x41 + 20 байт hash)
 * + 4 байта SHA256(SHA256())-чексумы кодируются в 34-символьную Base58-строку.
 *
 * Алгоритм стандартный (тот же, что в Bitcoin/Tron). Намеренно не используем bitcoinj,
 * чтобы не тянуть лишнюю зависимость ради одной функции.
 */
object CryptoBase58 {
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val BASE = ALPHABET.length

    /** Кодирует произвольный byte[] в Base58 строку (без чексумы). */
    fun encode(input: ByteArray): String {
        if (input.isEmpty()) return ""

        // Считаем ведущие нулевые байты — каждый превращается в символ '1' в выводе.
        var zeros = 0
        while (zeros < input.size && input[zeros] == 0.toByte()) zeros++

        // Копируем, чтобы не мутировать вход; делим длинное число на 58 пока не обнулится.
        val work = input.copyOf()
        val encoded = StringBuilder()
        var startAt = zeros
        while (startAt < work.size) {
            val mod = divmod58(work, startAt)
            if (work[startAt] == 0.toByte()) startAt++
            encoded.append(ALPHABET[mod.toInt() and 0xff])
        }

        // Возвращаем ведущие нули как '1'-ы.
        repeat(zeros) { encoded.append(ALPHABET[0]) }

        return encoded.reverse().toString()
    }

    /**
     * Base58Check: payload + 4-байтная чексума SHA256(SHA256(payload)).
     * Это формат адреса Tron (и Bitcoin).
     */
    fun encodeChecked(payload: ByteArray): String {
        val checksum = doubleSha256(payload).copyOfRange(0, 4)
        return encode(payload + checksum)
    }

    /** Декодирует Base58 строку обратно в байты. Бросает [IllegalArgumentException] на невалидный символ. */
    fun decode(input: String): ByteArray {
        if (input.isEmpty()) return ByteArray(0)

        // Переводим символы в их позиции в алфавите (0..57)
        val input58 = ByteArray(input.length)
        for (i in input.indices) {
            val c = input[i]
            val digit = ALPHABET.indexOf(c)
            require(digit >= 0) { "Invalid Base58 character '$c' at position $i" }
            input58[i] = digit.toByte()
        }

        // Ведущие нули в Base58 — это символы '1', напрямую в нули байтов
        var zeros = 0
        while (zeros < input58.size && input58[zeros] == 0.toByte()) zeros++

        // Делим big-endian число (база 58) на 256 и собираем байты с конца
        val decoded = ByteArray(input.length)
        var outputStart = decoded.size
        var inputStart = zeros
        while (inputStart < input58.size) {
            decoded[--outputStart] = divmod256(input58, inputStart)
            if (input58[inputStart] == 0.toByte()) inputStart++
        }

        // Пропускаем лишние ведущие нули в результате
        while (outputStart < decoded.size && decoded[outputStart] == 0.toByte()) outputStart++

        // Возвращаем ведущие нули как байты + полезная нагрузка
        return ByteArray(zeros) + decoded.copyOfRange(outputStart, decoded.size)
    }

    /**
     * Декодирует Base58Check, проверяя чексуму. Возвращает payload (без последних 4 байт).
     *
     * @throws IllegalArgumentException если чексума не сошлась
     */
    fun decodeChecked(input: String): ByteArray {
        val decoded = decode(input)
        require(decoded.size >= 4) { "Base58Check string too short: ${decoded.size}" }
        val payload = decoded.copyOfRange(0, decoded.size - 4)
        val checksum = decoded.copyOfRange(decoded.size - 4, decoded.size)
        val expected = doubleSha256(payload).copyOfRange(0, 4)
        require(checksum.contentEquals(expected)) { "Base58Check checksum mismatch" }
        return payload
    }

    /** Делит беззнаковое big-endian число на 58 in-place, возвращает остаток. */
    private fun divmod58(number: ByteArray, startAt: Int): Byte {
        var remainder = 0
        for (i in startAt until number.size) {
            val digit = number[i].toInt() and 0xff
            val temp = remainder * 256 + digit
            number[i] = (temp / BASE).toByte()
            remainder = temp % BASE
        }
        return remainder.toByte()
    }

    /** Делит беззнаковое big-endian число (база 58) на 256 in-place, возвращает остаток. */
    private fun divmod256(number58: ByteArray, startAt: Int): Byte {
        var remainder = 0
        for (i in startAt until number58.size) {
            val digit = number58[i].toInt() and 0xff
            val temp = remainder * BASE + digit
            number58[i] = (temp / 256).toByte()
            remainder = temp % 256
        }
        return remainder.toByte()
    }

    private fun doubleSha256(data: ByteArray): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        return sha.digest(sha.digest(data))
    }
}
