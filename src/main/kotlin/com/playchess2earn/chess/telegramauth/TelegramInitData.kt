package com.playchess2earn.chess.telegramauth

import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Verifies the `initData` Telegram hands a Mini App, as documented in
 * "Validating data received via the Mini App".
 *
 * `secret = HMAC_SHA256(key = "WebAppData", data = botToken)`, and the `hash`
 * field must equal `hex(HMAC_SHA256(key = secret, data = dataCheckString))`,
 * where the data-check string is every OTHER field as `key=value`, decoded,
 * sorted by key and joined with `\n`. Only someone holding the bot token can
 * produce it, so a valid hash means Telegram itself vouches for the user.
 */
object TelegramInitData {
    data class TelegramUser(
        val id: Long,
        val username: String?,
        val firstName: String?,
    )

    /** How far ahead of our clock `auth_date` may be before it reads as forged. */
    private val CLOCK_SKEW: Duration = Duration.ofMinutes(1)

    private val mapper = ObjectMapper()

    /**
     * The user this [initData] vouches for, or null for anything that does not
     * verify: no hash, a wrong one, data older than [maxAge] or from the
     * future, no user, or garbage. Never throws -- every refusal looks the
     * same to the caller.
     */
    fun verify(
        initData: String,
        botToken: String,
        now: Instant,
        maxAge: Duration,
    ): TelegramUser? =
        runCatching { verifyOrThrow(initData, botToken, now, maxAge) }.getOrNull()

    private fun verifyOrThrow(
        initData: String,
        botToken: String,
        now: Instant,
        maxAge: Duration,
    ): TelegramUser? {
        if (initData.isBlank() || botToken.isBlank()) return null

        val fields =
            initData
                .split("&")
                .filter { it.isNotEmpty() }
                .associate { pair ->
                    val separator = pair.indexOf('=')

                    require(separator > 0)

                    decode(pair.substring(0, separator)) to decode(pair.substring(separator + 1))
                }

        val hash = fields["hash"] ?: return null

        val dataCheckString =
            fields
                .filterKeys { it != "hash" }
                .toSortedMap()
                .entries
                .joinToString("\n") { "${it.key}=${it.value}" }

        val secret = hmac("WebAppData".toByteArray(), botToken.toByteArray())
        val expected = hmac(secret, dataCheckString.toByteArray())
        val given = hexToBytes(hash) ?: return null

        if (!MessageDigest.isEqual(expected, given)) return null

        val authDate = fields["auth_date"]?.toLongOrNull()?.let(Instant::ofEpochSecond) ?: return null

        if (authDate.isBefore(now.minus(maxAge)) || authDate.isAfter(now.plus(CLOCK_SKEW))) return null

        val user = mapper.readTree(fields["user"] ?: return null)
        val id = user.get("id")?.takeIf { it.isIntegralNumber }?.asLong() ?: return null

        return TelegramUser(
            id = id,
            username = user.get("username")?.asText()?.takeIf { it.isNotBlank() },
            firstName = user.get("first_name")?.asText()?.takeIf { it.isNotBlank() },
        )
    }

    private fun decode(value: String): String = URLDecoder.decode(value, Charsets.UTF_8)

    private fun hmac(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null

        return ByteArray(32) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }
}
