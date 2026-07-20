package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Date


/**
 * [AccountLock.isInForce] is the most load-bearing predicate in the feature: it
 * is what makes expiry computed rather than swept, so there is no cron job.
 */
class AccountLockTest {

    private val now = Date()
    private val yesterday = Date(now.time - 86_400_000)
    private val tomorrow = Date(now.time + 86_400_000)

    private fun user() =
        User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    private fun lock(lockedUntil: Date? = null, liftedAt: Date? = null) = AccountLock(
        user = user(),
        reason = "Engine assistance confirmed by Tribunal",
        lockedAt = yesterday,
        lockedUntil = lockedUntil,
        liftedAt = liftedAt,
    )

    @Test
    fun `a never-lifted lock with no term is permanent and stands`() {
        assertThat(lock(lockedUntil = null).isInForce(now)).isTrue()
    }

    @Test
    fun `a term in the future stands`() {
        assertThat(lock(lockedUntil = tomorrow).isInForce(now)).isTrue()
    }

    /**
     * The self-expiry contract, and the reason no scheduler exists. If this
     * regresses, every timed lock silently becomes permanent.
     */
    @Test
    fun `a term in the past has expired and no longer stands`() {
        assertThat(lock(lockedUntil = yesterday).isInForce(now)).isFalse()
    }

    @Test
    fun `a lifted lock does not stand even with a future term`() {
        assertThat(lock(lockedUntil = tomorrow, liftedAt = now).isInForce(now)).isFalse()
    }

    @Test
    fun `a lifted permanent lock does not stand`() {
        assertThat(lock(lockedUntil = null, liftedAt = now).isInForce(now)).isFalse()
    }
}
