package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Instant
import java.util.Date


class CryptoBalanceServiceTest {

    private val moneyService = mock(MoneyService::class.java)
    private val cryptoDepositRepository = mock(CryptoDepositRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val service = CryptoBalanceService(moneyService, cryptoDepositRepository, eventPublisher)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val address = CryptoAddress(
        user = user,
        network = CryptoNetwork.ETH,
        address = "0xabc",
        derivationIndex = 1L,
        derivationPath = "m/44'/60'/0'/0/1",
    )

    private fun deposit(
        status: CryptoDepositStatus,
        amountUsd: String,
        intent: CryptoDepositIntent? = null,
    ) = CryptoDeposit(
        id = 42L,
        user = user,
        address = address,
        intent = intent,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        txHash = "0xtx",
        logIndex = 0,
        amount = BigDecimal("10.123456"),
        amountUsd = BigDecimal(amountUsd),
        status = status,
    )

    @Test
    fun `credits a confirmed deposit once, flooring to the ledger's two decimals`() {
        given(cryptoDepositRepository.save(nn(any(CryptoDeposit::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDeposit>(0) }

        service.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.1299"))

        val amount = ArgumentCaptor.forClass(BigDecimal::class.java)
        verify(moneyService).credit(
            nn(any(User::class.java)),
            nn(amount.capture()),
            nn(eq(BalanceTxType.CRYPTO_DEPOSIT)),
            nn(eq("CryptoDeposit")),
            nn(eq("42")),
        )
        assertThat(amount.value).isEqualByComparingTo("10.12")

        val saved = ArgumentCaptor.forClass(CryptoDeposit::class.java)
        verify(cryptoDepositRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CryptoDepositStatus.CREDITED)
    }

    @Test
    fun `does nothing for a deposit that is not confirmed`() {
        listOf(
            CryptoDepositStatus.DETECTED,
            CryptoDepositStatus.CREDITED,
            CryptoDepositStatus.SWEPT,
        ).forEach { status ->
            service.creditDeposit(deposit(status, "10.00"))
        }

        verify(moneyService, never()).credit(
            nn(any(User::class.java)), nn(any(BigDecimal::class.java)),
            nn(any(BalanceTxType::class.java)), nn(any(String::class.java)), nn(any(String::class.java)),
        )
        verify(cryptoDepositRepository, never()).save(nn(any(CryptoDeposit::class.java)))
    }

    @Test
    fun `crediting does not lose the deposit request the transfer was matched to`() {
        // Crediting rebuilds the row through a hand-written `copy`. If the
        // request were dropped there, the wizard would go blank at the exact
        // moment it should say "credited".
        given(cryptoDepositRepository.save(nn(any(CryptoDeposit::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDeposit>(0) }

        val intent = CryptoDepositIntent(
            id = 7L,
            user = user,
            address = address,
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            expectedAmountUsd = BigDecimal("10.00"),
            expiresAt = Date.from(Instant.now().plusSeconds(600)),
        )

        service.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.00", intent = intent))

        val saved = ArgumentCaptor.forClass(CryptoDeposit::class.java)
        verify(cryptoDepositRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CryptoDepositStatus.CREDITED)
        assertThat(saved.value.intent).isSameAs(intent)
    }

    // --- A second source confirms before anything is credited (EG-860) --------

    private class FixedVerifier(
        override val network: CryptoNetwork,
        private val verdict: CryptoDepositVerdict,
    ) : CryptoDepositVerifier {
        var asked = 0

        override fun verify(deposit: CryptoDeposit): CryptoDepositVerdict {
            asked++

            return verdict
        }
    }

    private fun gated(verdict: CryptoDepositVerdict): Pair<CryptoBalanceService, FixedVerifier> {
        val verifier = FixedVerifier(CryptoNetwork.ETH, verdict)

        return CryptoBalanceService(moneyService, cryptoDepositRepository, eventPublisher, listOf(verifier)) to verifier
    }

    private fun verifyNoCredit() =
        verify(moneyService, never()).credit(
            nn(any(User::class.java)), nn(any(BigDecimal::class.java)),
            nn(any(BalanceTxType::class.java)), nn(any(String::class.java)), nn(any(String::class.java)),
        )

    @Test
    fun `a deposit the second source confirms is credited`() {
        given(cryptoDepositRepository.save(nn(any(CryptoDeposit::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDeposit>(0) }
        val (gatedService, verifier) = gated(CryptoDepositVerdict.MATCHES)

        gatedService.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.00"))

        assertThat(verifier.asked).isEqualTo(1)
        val saved = ArgumentCaptor.forClass(CryptoDeposit::class.java)
        verify(cryptoDepositRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CryptoDepositStatus.CREDITED)
    }

    @Test
    fun `a deposit the second source cannot see yet waits, untouched, for the next tick`() {
        val (gatedService, _) = gated(CryptoDepositVerdict.UNAVAILABLE)

        gatedService.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.00"))

        verifyNoCredit()
        verify(cryptoDepositRepository, never()).save(nn(any(CryptoDeposit::class.java)))
    }

    @Test
    fun `a deposit the second source contradicts is never credited and says why`() {
        given(cryptoDepositRepository.save(nn(any(CryptoDeposit::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDeposit>(0) }
        val (gatedService, _) = gated(CryptoDepositVerdict.MISMATCH)

        gatedService.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.00"))

        verifyNoCredit()
        val saved = ArgumentCaptor.forClass(CryptoDeposit::class.java)
        verify(cryptoDepositRepository).save(nn(saved.capture()))
        // Still CONFIRMED: should the second source have been the one wrong, the
        // next tick that agrees credits it with nobody touching the row.
        assertThat(saved.value.status).isEqualTo(CryptoDepositStatus.CONFIRMED)
        assertThat(saved.value.failureReason).contains("second chain source")
    }

    @Test
    fun `a network with no second source configured credits on the first, as off MAINNET`() {
        given(cryptoDepositRepository.save(nn(any(CryptoDeposit::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDeposit>(0) }
        val trxOnly = CryptoBalanceService(
            moneyService, cryptoDepositRepository, eventPublisher,
            listOf(FixedVerifier(CryptoNetwork.TRX, CryptoDepositVerdict.MISMATCH)),
        )

        trxOnly.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.00"))

        val saved = ArgumentCaptor.forClass(CryptoDeposit::class.java)
        verify(cryptoDepositRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CryptoDepositStatus.CREDITED)
    }

    @Test
    fun `every verdict is counted by network, for the alert that reads it`() {
        given(cryptoDepositRepository.save(nn(any(CryptoDeposit::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDeposit>(0) }
        val registry = io.micrometer.core.instrument.simple.SimpleMeterRegistry()
        val counted = CryptoBalanceService(
            moneyService, cryptoDepositRepository, eventPublisher,
            listOf(FixedVerifier(CryptoNetwork.ETH, CryptoDepositVerdict.MISMATCH)), registry,
        )

        counted.creditDeposit(deposit(CryptoDepositStatus.CONFIRMED, "10.00"))

        val count = registry.get("pc2e.crypto.deposit.verifications").tag("network", "ETH").tag("verdict", "MISMATCH").counter().count()
        assertThat(count).isEqualTo(1.0)
    }
}

