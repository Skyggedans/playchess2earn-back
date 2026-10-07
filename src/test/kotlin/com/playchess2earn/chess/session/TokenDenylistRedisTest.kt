package com.playchess2earn.chess.session

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The denylist asked about many sessions at once: what the presence sweep
 * does on every pass, for every socket its replica holds (EG-537). On a live
 * Redis, with the keys a revoke really writes.
 */
class TokenDenylistRedisTest : RedisTest() {
    private val props = JwtProperties(secretKey = "test-secret", accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168)

    private val roundTrips = AtomicInteger()

    private val denylist = TokenDenylistService(countingTemplate(roundTrips), props)

    @Test
    fun `of many sessions, exactly the revoked ones are named`() {
        denylist.revoke("a")
        denylist.revoke("c")

        assertThat(denylist.revokedAmong(listOf("a", "b", "c", "d"))).containsExactlyInAnyOrder("a", "c")
    }

    @Test
    fun `however many sessions are asked about, Redis is asked once`() {
        denylist.revoke("a")
        roundTrips.set(0)

        denylist.revokedAmong((1..50).map { "s$it" } + "a")

        assertThat(roundTrips.get()).isEqualTo(1)
    }

    @Test
    fun `no session asked about, Redis is not asked`() {
        assertThat(denylist.revokedAmong(emptyList())).isEmpty()
        assertThat(roundTrips.get()).isZero()
    }
}
