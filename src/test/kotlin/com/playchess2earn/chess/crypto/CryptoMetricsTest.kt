package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * A withdrawal that waits for a receipt far longer than a block or two is the
 * one symptom every stuck send shares (EG-514): the alert
 * CryptoWithdrawalStuck reads this gauge.
 */
class CryptoMetricsTest {
    private val now = Instant.parse("2026-10-11T12:00:00Z")
    private val withdrawals = mock(CryptoWithdrawalRepository::class.java)
    private val syncStates = mock(CryptoSyncStateRepository::class.java)
    private val registry = SimpleMeterRegistry()

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun processing(
        network: CryptoNetwork,
        waited: Duration?,
    ) = CryptoWithdrawal(
        user = user,
        network = network,
        token = CryptoToken.USDT,
        toAddress = "0xdest",
        amount = BigDecimal("100"),
        amountUsd = BigDecimal("100"),
        feeUsd = BigDecimal("1"),
        totalChargeUsd = BigDecimal("100"),
        netAmount = BigDecimal("99"),
        status = CryptoWithdrawalStatus.PROCESSING,
        submittedAt = waited?.let { Date.from(now - it) },
    )

    private fun oldest(network: CryptoNetwork): Double {
        CryptoMetrics(
            registry,
            syncStates,
            mock(CryptoDepositRepository::class.java),
            mock(CryptoReconciliationService::class.java),
            withdrawals,
            Clock.fixed(now, ZoneOffset.UTC),
        )

        return registry
            .get("pc2e.crypto.withdrawals.processing.oldest.seconds")
            .tag("network", network.name)
            .gauge()
            .value()
    }

    @Test
    fun `reports how long the oldest PROCESSING withdrawal of a network has waited`() {
        given(withdrawals.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(
            listOf(
                processing(CryptoNetwork.ETH, Duration.ofMinutes(5)),
                processing(CryptoNetwork.ETH, Duration.ofMinutes(30)),
                processing(CryptoNetwork.TRX, Duration.ofMinutes(45)),
                processing(CryptoNetwork.ETH, null),
            ),
        )

        assertThat(oldest(CryptoNetwork.ETH)).isEqualTo(1800.0)
    }

    @Test
    fun `reads zero when nothing is PROCESSING`() {
        given(withdrawals.findAllByStatus(CryptoWithdrawalStatus.PROCESSING)).willReturn(emptyList())

        assertThat(oldest(CryptoNetwork.ETH)).isEqualTo(0.0)
    }

    /**
     * A node that is down, rate-limited or unreachable leaves the lag at zero:
     * the head it last saw is the head it still reports. What stops is the
     * monitor saving its row each tick, so the alert CryptoChainSyncStalled
     * reads how long ago that last happened (EG-859).
     */
    private fun syncAge(network: CryptoNetwork): Double {
        CryptoMetrics(
            registry,
            syncStates,
            mock(CryptoDepositRepository::class.java),
            mock(CryptoReconciliationService::class.java),
            withdrawals,
            Clock.fixed(now, ZoneOffset.UTC),
        )

        return registry
            .get("pc2e.crypto.sync.age.seconds")
            .tag("network", network.name)
            .gauge()
            .value()
    }

    @Test
    fun `reports how long ago a network's deposit monitor last saved its sync point`() {
        val state =
            CryptoSyncState(network = CryptoNetwork.TRX, lastProcessedBlock = 10, latestKnownBlock = 10).apply {
                updatedAt = Date.from(now - Duration.ofMinutes(15))
            }
        given(syncStates.findByNetwork(CryptoNetwork.TRX)).willReturn(state)

        assertThat(syncAge(CryptoNetwork.TRX)).isEqualTo(900.0)
    }

    @Test
    fun `reads zero for a network that has never synced, as one switched off`() {
        given(syncStates.findByNetwork(CryptoNetwork.ETH)).willReturn(null)

        assertThat(syncAge(CryptoNetwork.ETH)).isEqualTo(0.0)
    }
}
