package com.playchess2earn.chess.telegramauth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant


class TelegramInitDataTest {

    private val botToken = "123456:TEST-token"
    private val now = Instant.parse("2026-11-25T02:00:00Z")
    private val maxAge = Duration.ofHours(24)

    @Test
    fun `initData signed with the bot token is accepted and yields the Telegram user`() {
        val user = TelegramInitData.verify(signed(), botToken, now, maxAge)

        assertThat(user).isNotNull
        assertThat(user!!.id).isEqualTo(424242L)
        assertThat(user.username).isEqualTo("ann_lee")
        assertThat(user.firstName).isEqualTo("Ann")
    }

    @Test
    fun `a field changed after signing is refused`() {
        val tampered = signed().replace("424242", "424243")

        assertThat(TelegramInitData.verify(tampered, botToken, now, maxAge)).isNull()
    }

    @Test
    fun `initData signed with another bot's token is refused`() {
        assertThat(TelegramInitData.verify(signed(token = "999:other"), botToken, now, maxAge)).isNull()
    }

    @Test
    fun `initData without a hash is refused`() {
        val unsigned = signed().split("&").filterNot { it.startsWith("hash=") }.joinToString("&")

        assertThat(TelegramInitData.verify(unsigned, botToken, now, maxAge)).isNull()
    }

    @Test
    fun `initData older than the allowed age is refused`() {
        val stale = signed(authDate = now.minus(maxAge).minusSeconds(1))

        assertThat(TelegramInitData.verify(stale, botToken, now, maxAge)).isNull()
    }

    @Test
    fun `initData dated in the future beyond the clock skew is refused`() {
        val future = signed(authDate = now.plusSeconds(600))

        assertThat(TelegramInitData.verify(future, botToken, now, maxAge)).isNull()
    }

    @Test
    fun `initData without a user is refused`() {
        assertThat(TelegramInitData.verify(signed(user = null), botToken, now, maxAge)).isNull()
    }

    @Test
    fun `garbage is refused rather than thrown`() {
        assertThat(TelegramInitData.verify("%%%&&&==", botToken, now, maxAge)).isNull()
        assertThat(TelegramInitData.verify("", botToken, now, maxAge)).isNull()
    }

    private fun signed(
        token: String = botToken,
        authDate: Instant = now.minusSeconds(60),
        user: String? = SignedInitData.userJson(),
    ): String = SignedInitData.of(token, authDate, user)
}
