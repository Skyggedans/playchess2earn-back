package com.playchess2earn.chess.telegramauth

import java.net.URLEncoder
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Mini App `initData` signed the way Telegram documents it, independently of
 * the production code: `secret = HMAC_SHA256(key = "WebAppData", data =
 * botToken)`, then `hash = hex(HMAC_SHA256(key = secret, data = the sorted
 * "k=v" lines))`.
 */
object SignedInitData {
    fun userJson(
        id: Long = 424242,
        username: String? = "ann_lee",
        firstName: String = "Ann",
    ): String =
        buildString {
            append("""{"id":$id,"first_name":"$firstName","last_name":"Lee"""")
            if (username != null) append(""","username":"$username"""")
            append(""","language_code":"en"}""")
        }

    fun of(
        token: String,
        authDate: Instant,
        user: String? = userJson(),
    ): String {
        val fields =
            buildMap {
                put("auth_date", authDate.epochSecond.toString())
                put("query_id", "AAHdF6IQAAAAAN0XohDhrOrc")
                if (user != null) put("user", user)
            }

        val dataCheckString = fields.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
        val secret = hmac("WebAppData".toByteArray(), token.toByteArray())
        val hash = hmac(secret, dataCheckString.toByteArray()).joinToString("") { "%02x".format(it) }

        return (fields + ("hash" to hash)).entries.joinToString("&") {
            "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}"
        }
    }

    private fun hmac(
        key: ByteArray,
        data: ByteArray,
    ): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }
}
