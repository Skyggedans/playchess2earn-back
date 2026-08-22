package com.playchess2earn.chess.shared.reputation

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration

/**
 * The perks table, made real.
 *
 * Until this guard existed the reputation band was a coloured label: the profile
 * promised "stake capped at $10 · withdrawals held 48 h" and "no tournaments ·
 * payouts reviewed before release", and nothing anywhere enforced a word of it.
 * These pin each promise to the code that keeps it.
 */
class ReputationGuardTest {
    private val port = mock(ReputationStandingPort::class.java)

    private fun guard(enforce: Boolean = true) =
        ReputationGuard(port, ReputationGatingProperties(enforce = enforce))

    private fun standing(
        band: ReputationBand,
        reverify: Boolean = false,
    ) {
        given(port.standingFor(1L))
            .willReturn(ReputationStanding(score = band.min, band = band, reverificationRequired = reverify))
    }

    private fun stake(
        amount: String,
        enforce: Boolean = true,
        userId: Long? = 1L,
    ) = guard(enforce).requireStakeAllowed(userId, BigDecimal(amount))

    // ------------------------------------------------------------ the cap

    @Test
    fun `a warning-band stake over the cap is refused`() {
        standing(ReputationBand.WARNING)

        assertThatThrownBy { stake("25.00") }
            .isInstanceOf(CodedApiException::class.java)
            .satisfies({
                val e = it as CodedApiException

                assertThat(e.statusCode).isEqualTo(HttpStatus.CONFLICT)
                // Distinct from RG_STAKE_LIMIT: "we set this" and "you set this"
                // are different panels, and they share a status.
                assertThat(e.code).isEqualTo(ApiErrorCode.REPUTATION_STAKE_CAP)
            })
    }

    @Test
    fun `a warning-band stake at exactly the cap is allowed`() {
        standing(ReputationBand.WARNING)

        stake("10.00")
    }

    @Test
    fun `a good-band stake is never refused`() {
        standing(ReputationBand.GOOD)

        stake("1000.00")
    }

    @Test
    fun `a restricted account is held to the cap too`() {
        // Worse than WARNING must not mean more permissive than WARNING.
        standing(ReputationBand.RESTRICTED)

        assertThatThrownBy { stake("25.00") }.isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `a free game is never gated`() {
        standing(ReputationBand.RESTRICTED, reverify = true)

        stake("0")
    }

    /** A transient `User` built from a String principal has no id. */
    @Test
    fun `a null user id is never gated`() {
        stake("1000.00", userId = null)
    }

    @Test
    fun `a player with no reputation row is never gated`() {
        given(port.standingFor(1L)).willReturn(null)

        stake("1000.00")
    }

    @Test
    fun `enforce off refuses nothing`() {
        standing(ReputationBand.RESTRICTED, reverify = true)

        stake("1000.00", enforce = false)

        assertThat(guard(enforce = false).tournamentsAllowed(1L)).isTrue()
        assertThat(guard(enforce = false).payoutPolicy(1L)).isEqualTo(ReputationPayoutPolicy.NORMAL)
    }

    // -------------------------------------------------- e-mail re-confirmation

    /**
     * Checked before the cap: a restricted account cannot stake at ALL until it
     * confirms, so naming the cap would send them to fix the wrong thing.
     */
    @Test
    fun `a restricted account that has not re-confirmed is refused whatever the stake`() {
        standing(ReputationBand.RESTRICTED, reverify = true)

        assertThatThrownBy { stake("1.00") }
            .isInstanceOf(CodedApiException::class.java)
            .satisfies({
                assertThat((it as CodedApiException).code).isEqualTo(ApiErrorCode.REPUTATION_REVERIFY_EMAIL)
            })
    }

    // ----------------------------------------------------------- tournaments

    @Test
    fun `a restricted account may not enter tournaments`() {
        standing(ReputationBand.RESTRICTED)

        assertThat(guard().tournamentsAllowed(1L)).isFalse()
    }

    @Test
    fun `a warned account may still enter tournaments`() {
        standing(ReputationBand.WARNING)

        assertThat(guard().tournamentsAllowed(1L)).isTrue()
    }

    // --------------------------------------------------------------- payouts

    @Test
    fun `a warning-band payout carries the forty-eight hour delay`() {
        standing(ReputationBand.WARNING)

        assertThat(guard().payoutPolicy(1L)).isEqualTo(ReputationPayoutPolicy.DELAYED)
        assertThat(guard().payoutDelay).isEqualTo(Duration.ofHours(48))
    }

    /**
     * "Payouts reviewed before release" — deliberately NOT the mockup's
     * "escrow-only payouts", which describes nothing that exists.
     */
    @Test
    fun `a restricted-band payout waits for a human`() {
        standing(ReputationBand.RESTRICTED)

        assertThat(guard().payoutPolicy(1L)).isEqualTo(ReputationPayoutPolicy.MANUAL)
    }

    @Test
    fun `a good-band payout is not held at all`() {
        standing(ReputationBand.GOOD)

        assertThat(guard().payoutPolicy(1L)).isEqualTo(ReputationPayoutPolicy.NORMAL)
    }

    // ------------------------------------------------- the cap, as a number

    /**
     * The staking form declines BEFORE the request, using this, rather than
     * parsing a refusal afterwards — the doctrine `ResponsiblePlayPort` states.
     * So the number the form draws and the number the guard throws on have to be
     * the same one.
     */
    @Test
    fun `the cap the form is told about is the cap the guard enforces`() {
        standing(ReputationBand.WARNING)

        assertThat(guard().stakeCapFor(1L)).isEqualByComparingTo("10.00")

        standing(ReputationBand.GOOD)

        assertThat(guard().stakeCapFor(1L)).isNull()
    }

    @Test
    fun `enforce off reports no cap at all`() {
        standing(ReputationBand.RESTRICTED)

        assertThat(guard(enforce = false).stakeCapFor(1L)).isNull()
    }
}
