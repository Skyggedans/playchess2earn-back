package com.playchess2earn.chess.shared.responsible

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.reputation.ReputationBand
import com.playchess2earn.chess.shared.reputation.ReputationGatingProperties
import com.playchess2earn.chess.shared.reputation.ReputationGuard
import com.playchess2earn.chess.shared.reputation.ReputationStanding
import com.playchess2earn.chess.shared.reputation.ReputationStandingPort
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * Two guards, one throw site.
 *
 * Six staking paths call `requireStakeAllowed`, and each of them growing a second
 * call to a second guard is exactly how one ends up missing it. So the band check
 * lives INSIDE the responsible guard, and these pin the order and the codes.
 */
class ResponsibleGuardOrderTest {
    private val responsiblePlayPort = mock(ResponsiblePlayPort::class.java)
    private val standingPort = mock(ReputationStandingPort::class.java)

    private val guard =
        ResponsibleGuard(
            responsiblePlayPort,
            ReputationGuard(standingPort, ReputationGatingProperties()),
        )

    private fun band(b: ReputationBand) {
        given(standingPort.standingFor(1L)).willReturn(ReputationStanding(score = b.min, band = b))
    }

    /**
     * The platform's rule outranks the player's own. Told about their own limit
     * first, a warned player would go and raise it and still be refused.
     */
    @Test
    fun `the band cap is checked before the self-set limit`() {
        band(ReputationBand.WARNING)

        assertThatThrownBy { guard.requireStakeAllowed(1L, BigDecimal("25.00")) }
            .satisfies({
                assertThat((it as CodedApiException).code).isEqualTo(ApiErrorCode.REPUTATION_STAKE_CAP)
            })

        verify(responsiblePlayPort, never()).stakeRefusal(1L, BigDecimal("25.00"))
    }

    @Test
    fun `a stake the band allows still faces the player's own limit`() {
        band(ReputationBand.GOOD)
        given(responsiblePlayPort.stakeRefusal(1L, BigDecimal("25.00")))
            .willReturn(ResponsibleRefusal(ApiErrorCode.RG_STAKE_LIMIT, "Over the cap you set"))

        assertThatThrownBy { guard.requireStakeAllowed(1L, BigDecimal("25.00")) }
            .satisfies({
                assertThat((it as CodedApiException).code).isEqualTo(ApiErrorCode.RG_STAKE_LIMIT)
            })
    }

    @Test
    fun `a free game reaches neither guard`() {
        guard.requireStakeAllowed(1L, BigDecimal.ZERO)

        verify(responsiblePlayPort, never()).stakeRefusal(1L, BigDecimal.ZERO)
    }
}
