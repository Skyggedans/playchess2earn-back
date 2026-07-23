package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal

class CryptoSweepServiceTest {
    private val cryptoDepositRepository = mock(CryptoDepositRepository::class.java)
    private val sweeper = mock(CryptoSweeper::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val address =
        CryptoAddress(
            user = user,
            network = CryptoNetwork.ETH,
            address = "0xabc",
            derivationIndex = 1L,
            derivationPath = "m",
        )

    private fun deposit(
        status: CryptoDepositStatus,
        amountUsd: String,
        sweepTxHash: String? = null,
    ) = CryptoDeposit(
        id = 1L,
        user = user,
        address = address,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        txHash = "0xtx",
        logIndex = 0,
        amount = BigDecimal("50"),
        amountUsd = BigDecimal(amountUsd),
        status = status,
        sweepTxHash = sweepTxHash,
    )

    private fun service(threshold: String): CryptoSweepService {
        given(sweeper.network).willReturn(CryptoNetwork.ETH)
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(sweepThresholdUsd = BigDecimal(threshold)),
                    ),
            )
        return CryptoSweepService(listOf(sweeper), properties, cryptoDepositRepository)
    }

    private fun givenDeposits(vararg deposits: CryptoDeposit) {
        // The sweep loads via the fetch-join finder (address eagerly initialised)
        // so the scheduler thread can read it without an open session.
        given(
            cryptoDepositRepository.findAllForSweep(
                nn(any(CryptoNetwork::class.java)),
                nn(any()),
            ),
        ).willReturn(deposits.toList())
    }

    @Test
    fun `leaves a credited deposit below the sweep threshold untouched`() {
        givenDeposits(deposit(CryptoDepositStatus.CREDITED, "5.00"))

        service(threshold = "10.00").sweepPending(CryptoNetwork.ETH)

        verify(sweeper, never()).sweep(nn(any(CryptoDeposit::class.java)))
        verify(sweeper, never()).pollSweep(nn(any(CryptoDeposit::class.java)))
    }

    @Test
    fun `sweeps a credited deposit at or above the threshold`() {
        givenDeposits(deposit(CryptoDepositStatus.CREDITED, "25.00"))

        service(threshold = "10.00").sweepPending(CryptoNetwork.ETH)

        verify(sweeper).sweep(nn(any(CryptoDeposit::class.java)))
    }

    @Test
    fun `polls an in-progress sweep that already has a broadcast tx`() {
        givenDeposits(deposit(CryptoDepositStatus.SWEEPING, "25.00", sweepTxHash = "0xsweep"))

        service(threshold = "10.00").sweepPending(CryptoNetwork.ETH)

        verify(sweeper).pollSweep(nn(any(CryptoDeposit::class.java)))
        verify(sweeper, never()).sweep(nn(any(CryptoDeposit::class.java)))
    }
}
