package com.playchess2earn.chess

import com.playchess2earn.chess.chat.ChatLimitsProperties
import com.playchess2earn.chess.chat.ChatRateLimiter
import com.playchess2earn.chess.clienterror.ClientErrorProperties
import com.playchess2earn.chess.clienterror.ClientErrorRateLimiter
import com.playchess2earn.chess.puzzle.PuzzleGuard
import com.playchess2earn.chess.walletauth.SiweNonceStore
import com.playchess2earn.chess.walletauth.WalletAuthProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Every Redis counter that limits what a player may do expires (EG-526).
 *
 * Each counted with INCR and set its window's TTL in a second call, made only
 * when the count said "first hit". A second call that never came -- a replica
 * killed between the two, a timeout, a blip -- left a counter with no TTL,
 * which only grows: the action it limits was refused for good. Chat, the
 * client-error intake, a puzzle submit, a wallet sign-in.
 *
 * A counter stranded that way by the old code needs no cleanup: it gets its
 * window on its next hit, and expires one window later.
 *
 * The game's "+15 s" counter is GameServiceClockTest's: it needs that harness.
 */
class CounterWindowTest : RedisTest() {
    @ParameterizedTest
    @MethodSource("sites")
    fun `the hit that creates a counter gives it the window`(site: Site) {
        site.hit()

        assertThat(ttlOf(site.key)).isBetween(1L, site.window.toMillis())
    }

    @ParameterizedTest
    @MethodSource("sites")
    fun `a counter left with no TTL gets one on its next hit`(site: Site) {
        stringRedisTemplate.opsForValue().set(site.key, "1")

        assertThat(ttlOf(site.key)).isEqualTo(-1L)

        site.hit()

        assertThat(ttlOf(site.key)).isBetween(1L, site.window.toMillis())
        assertThat(stringRedisTemplate.opsForValue().get(site.key)!!.toLong()).isGreaterThan(1L)
    }

    @ParameterizedTest
    @MethodSource("sites")
    fun `a later hit leaves the window where it was`(site: Site) {
        // Restarting the TTL on every hit would let a steady drip hold the
        // window open for ever and never reset the count.
        site.hit()
        stringRedisTemplate.expire(site.key, Duration.ofMillis(SHORTENED_MS))

        site.hit()

        assertThat(ttlOf(site.key)).isBetween(1L, SHORTENED_MS)
    }

    private fun ttlOf(key: String): Long = stringRedisTemplate.getExpire(key, TimeUnit.MILLISECONDS)

    class Site(
        private val name: String,
        val key: String,
        val window: Duration,
        val hit: () -> Unit,
    ) {
        override fun toString() = name
    }

    companion object {
        private const val SHORTENED_MS = 1_500L

        private fun chat() = ChatRateLimiter(RedisTest.stringRedisTemplate, ChatLimitsProperties())

        private fun clientErrors() = ClientErrorRateLimiter(RedisTest.stringRedisTemplate, ClientErrorProperties())

        @JvmStatic
        fun sites(): List<Site> =
            listOf(
                Site("a chat message", "chat:rate:7", ChatLimitsProperties().window) {
                    chat().check(7, "hello")
                },
                Site("a chat report", "chat:report:7", Duration.ofHours(1)) {
                    chat().checkReport(7)
                },
                Site("a caller's client errors", "clienterror:rate:u:7", Duration.ofMinutes(1)) {
                    clientErrors().allow("u:7", 3)
                },
                Site("everybody's client errors", "clienterror:rate:global", Duration.ofMinutes(1)) {
                    clientErrors().allow("u:7", 3)
                },
                Site("a puzzle submit", "puzzle:submit:s-1:7", Duration.ofSeconds(2)) {
                    PuzzleGuard(RedisTest.redisTemplate).requireSubmitAllowance("s-1", 7)
                },
                Site("a wallet sign-in challenge", "siwe:issue:203.0.113.9", Duration.ofHours(1)) {
                    SiweNonceStore(RedisTest.redisTemplate, WalletAuthProperties()).allowIssue("203.0.113.9")
                },
            )
    }
}
