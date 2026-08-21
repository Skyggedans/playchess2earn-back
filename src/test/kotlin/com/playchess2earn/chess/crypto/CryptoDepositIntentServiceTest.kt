package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.Date
import java.util.Optional

class CryptoDepositIntentServiceTest {
    private val cryptoDepositIntentRepository = mock(CryptoDepositIntentRepository::class.java)
    private val cryptoDepositRepository = mock(CryptoDepositRepository::class.java)
    private val cryptoAddressService = mock(CryptoAddressService::class.java)
    private val moneyService = mock(MoneyService::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val stranger = User(id = 2L, email = "s@example.com", nickname = "s", roles = listOf(UserRole.USER))

    private val address =
        CryptoAddress(
            id = 5L,
            user = user,
            network = CryptoNetwork.ETH,
            address = "0xdeposit",
            derivationIndex = 1L,
            derivationPath = "m/44'/60'/0'/0/1",
        )

    private fun service(
        minDeposit: String = "10.00",
        tolerance: String = "0.01",
    ): CryptoDepositIntentService {
        val properties =
            CryptoProperties(
                networks =
                    CryptoProperties.Networks(
                        eth = CryptoProperties.Network(enabled = true, minDepositUsd = BigDecimal(minDeposit)),
                        trx = CryptoProperties.Network(enabled = false),
                    ),
                deposit = CryptoProperties.Deposit(matchToleranceUsd = BigDecimal(tolerance)),
            )

        return CryptoDepositIntentService(
            properties,
            cryptoDepositIntentRepository,
            cryptoDepositRepository,
            cryptoAddressService,
            moneyService,
            mock(ResponsibleGuard::class.java),
        )
    }

    private fun intent(
        expected: String = "25.00",
        status: CryptoDepositIntentStatus = CryptoDepositIntentStatus.OPEN,
        expiresAt: Instant = Instant.now().plusSeconds(600),
        owner: User = user,
    ) = CryptoDepositIntent(
        id = 42L,
        user = owner,
        address = address,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        expectedAmountUsd = BigDecimal(expected),
        status = status,
        expiresAt = Date.from(expiresAt),
    )

    private fun deposit(
        amountUsd: String,
        status: CryptoDepositStatus = CryptoDepositStatus.CREDITED,
        attached: CryptoDepositIntent? = null,
    ) = CryptoDeposit(
        user = user,
        address = address,
        intent = attached,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        txHash = "0xtx$amountUsd$status",
        logIndex = 0,
        amount = BigDecimal(amountUsd),
        amountUsd = BigDecimal(amountUsd),
        status = status,
    )

    // ------------------------------------------------------------ derived state

    @Test
    fun `nothing has arrived inside the window, so the wizard waits`() {
        assertThat(service().state(intent(), emptyList())).isEqualTo(CryptoDepositIntentState.AWAITING)
    }

    @Test
    fun `a transfer still gathering confirmations shows as detected`() {
        val state = service().state(intent(), listOf(deposit("25.00", CryptoDepositStatus.DETECTED)))

        assertThat(state).isEqualTo(CryptoDepositIntentState.DETECTED)
    }

    @Test
    fun `less than was promised is an underpayment`() {
        val state = service().state(intent(expected = "25.00"), listOf(deposit("18.00")))

        assertThat(state).isEqualTo(CryptoDepositIntentState.PARTIAL)
    }

    @Test
    fun `the promised amount, give or take the tolerance, is a match`() {
        val service = service(tolerance = "0.01")

        // A cent short must not read as an underpayment forever: the USD value
        // is floored at detection and exchanges take their own cut.
        assertThat(service.state(intent(expected = "25.00"), listOf(deposit("24.99"))))
            .isEqualTo(CryptoDepositIntentState.MATCHED)
        assertThat(service.state(intent(expected = "25.00"), listOf(deposit("25.00"))))
            .isEqualTo(CryptoDepositIntentState.MATCHED)
        assertThat(service.state(intent(expected = "25.00"), listOf(deposit("25.01"))))
            .isEqualTo(CryptoDepositIntentState.MATCHED)
        assertThat(service.state(intent(expected = "25.00"), listOf(deposit("24.98"))))
            .isEqualTo(CryptoDepositIntentState.PARTIAL)
    }

    @Test
    fun `more than was promised is an overpayment`() {
        val state = service().state(intent(expected = "25.00"), listOf(deposit("32.00")))

        assertThat(state).isEqualTo(CryptoDepositIntentState.OVERPAID)
    }

    @Test
    fun `two transfers are added up before being judged`() {
        val state = service().state(intent(expected = "25.00"), listOf(deposit("18.00"), deposit("7.00")))

        assertThat(state).isEqualTo(CryptoDepositIntentState.MATCHED)
    }

    @Test
    fun `the window closing on an empty address is the only way to expire`() {
        val lapsed = intent(expiresAt = Instant.now().minusSeconds(60))

        assertThat(service().state(lapsed, emptyList())).isEqualTo(CryptoDepositIntentState.EXPIRED)
    }

    @Test
    fun `money that arrived outlives the window`() {
        // Saying "expired" while the transfer is landing and being credited
        // would be a lie -- it is credited either way.
        val lapsed = intent(expected = "25.00", expiresAt = Instant.now().minusSeconds(60))

        assertThat(service().state(lapsed, listOf(deposit("25.00")))).isEqualTo(CryptoDepositIntentState.MATCHED)
        assertThat(service().state(lapsed, listOf(deposit("18.00")))).isEqualTo(CryptoDepositIntentState.PARTIAL)
    }

    @Test
    fun `a reorged transfer and nothing else reads as rejected`() {
        val state = service().state(intent(), listOf(deposit("25.00", CryptoDepositStatus.FAILED)))

        assertThat(state).isEqualTo(CryptoDepositIntentState.REJECTED)
    }

    @Test
    fun `a reorged transfer does not hide the money that stayed`() {
        val state =
            service().state(
                intent(expected = "25.00"),
                listOf(deposit("5.00", CryptoDepositStatus.FAILED), deposit("25.00")),
            )

        assertThat(state).isEqualTo(CryptoDepositIntentState.MATCHED)
    }

    @Test
    fun `a failed transfer is left out of what was received`() {
        val received = service().receivedUsd(listOf(deposit("5.00", CryptoDepositStatus.FAILED), deposit("18.00")))

        assertThat(received).isEqualByComparingTo("18.00")
    }

    @Test
    fun `a cancelled request says so, whatever landed on it`() {
        val cancelled = intent(status = CryptoDepositIntentStatus.CANCELLED)

        assertThat(service().state(cancelled, listOf(deposit("25.00")))).isEqualTo(CryptoDepositIntentState.CANCELLED)
    }

    @Test
    fun `a replaced request says so, so the client stops polling it`() {
        val superseded = intent(status = CryptoDepositIntentStatus.SUPERSEDED)

        assertThat(service().state(superseded, emptyList())).isEqualTo(CryptoDepositIntentState.SUPERSEDED)
    }

    // -------------------------------------------------------------- lifecycle

    /** What `toDto` reads on its way out of every write path. */
    private fun stubMapping() {
        given(cryptoDepositRepository.findAllByIntentIdOrderByCreatedAtAsc(anyLong()))
            .willReturn(emptyList())
        given(
            cryptoDepositRepository.findAllByUserIdAndNetworkAndIntentIsNullAndCreatedAtAfterOrderByCreatedAtAsc(
                anyLong(),
                nn(any(CryptoNetwork::class.java)),
                nn(any(Date::class.java)),
            ),
        ).willReturn(emptyList())
    }

    private fun stubCreate() {
        stubMapping()
        given(cryptoAddressService.getOrCreate(nn(any(User::class.java)), nn(any(CryptoNetwork::class.java))))
            .willReturn(address)
        // Standing in for the id the database assigns on insert.
        given(cryptoDepositIntentRepository.saveAndFlush(nn(any(CryptoDepositIntent::class.java))))
            .willAnswer { inv ->
                val saved = inv.getArgument<CryptoDepositIntent>(0)

                CryptoDepositIntent(
                    id = 42L,
                    user = saved.user,
                    address = saved.address,
                    network = saved.network,
                    token = saved.token,
                    expectedAmountUsd = saved.expectedAmountUsd,
                    status = saved.status,
                    expiresAt = saved.expiresAt,
                )
            }
        given(cryptoDepositIntentRepository.save(nn(any(CryptoDepositIntent::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoDepositIntent>(0) }
        given(
            cryptoDepositIntentRepository.findAllByUserIdAndNetworkAndTokenAndStatus(
                anyLong(),
                nn(any(CryptoNetwork::class.java)),
                nn(any(CryptoToken::class.java)),
                nn(any(CryptoDepositIntentStatus::class.java)),
            ),
        ).willReturn(emptyList())
    }

    @Test
    fun `creating a request replaces the one already open for that network and token`() {
        stubCreate()
        val open = intent()
        given(
            cryptoDepositIntentRepository.findAllByUserIdAndNetworkAndTokenAndStatus(
                1L,
                CryptoNetwork.ETH,
                CryptoToken.USDT,
                CryptoDepositIntentStatus.OPEN,
            ),
        ).willReturn(listOf(open))

        service().create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("25.00"))

        val saved = ArgumentCaptor.forClass(CryptoDepositIntent::class.java)
        verify(cryptoDepositIntentRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CryptoDepositIntentStatus.SUPERSEDED)
        assertThat(saved.value.closedAt).isNotNull()
    }

    @Test
    fun `a request below the network minimum is refused`() {
        stubCreate()

        assertThatThrownBy { service(minDeposit = "10.00").create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("5")) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)

        verify(cryptoDepositIntentRepository, never()).saveAndFlush(nn(any(CryptoDepositIntent::class.java)))
    }

    @Test
    fun `a request on a disabled network is refused`() {
        stubCreate()

        assertThatThrownBy { service().create(user, CryptoNetwork.TRX, CryptoToken.USDT, BigDecimal("25")) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `a request stops accepting arrivals one window after it was made`() {
        stubCreate()

        val before = Instant.now()
        val created = service().create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("25.00"))

        // The default window is 30 minutes.
        assertThat(Instant.ofEpochMilli(created.expiresAt))
            .isBetween(before.plusSeconds(1740), Instant.now().plusSeconds(1801))
    }

    @Test
    fun `two requests made at once leave exactly one open`() {
        stubCreate()
        val winner = intent()
        given(cryptoDepositIntentRepository.saveAndFlush(nn(any(CryptoDepositIntent::class.java))))
            .willThrow(DataIntegrityViolationException("uq_crypto_deposit_intents_open"))
        given(
            cryptoDepositIntentRepository.findAllByUserIdAndNetworkAndTokenAndStatus(
                1L,
                CryptoNetwork.ETH,
                CryptoToken.USDT,
                CryptoDepositIntentStatus.OPEN,
            ),
        ).willReturn(emptyList(), listOf(winner))

        val result = service().create(user, CryptoNetwork.ETH, CryptoToken.USDT, BigDecimal("25.00"))

        assertThat(result.id).isEqualTo(winner.id)
    }

    @Test
    fun `cancelling twice is not an error`() {
        stubMapping()
        val cancelled = intent(status = CryptoDepositIntentStatus.CANCELLED)
        given(cryptoDepositIntentRepository.findById(42L)).willReturn(Optional.of(cancelled))

        val result = service().cancel(user, 42L)

        assertThat(result.state).isEqualTo(CryptoDepositIntentState.CANCELLED)
        verify(cryptoDepositIntentRepository, never()).save(nn(any(CryptoDepositIntent::class.java)))
    }

    @Test
    fun `another player's request is not found, rather than forbidden`() {
        // A 403 would confirm the row exists, which leaks their wallet activity.
        given(cryptoDepositIntentRepository.findById(42L)).willReturn(Optional.of(intent(owner = stranger)))

        assertThatThrownBy { service().status(user, 42L) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND)
    }

    @Test
    fun `a request is read and mapped without touching a detached association`() {
        // The address is lazy and open-in-view is off, so loading and mapping
        // have to happen together or the response 500s on a proxy.
        stubMapping()
        given(cryptoDepositIntentRepository.findById(42L)).willReturn(Optional.of(intent()))

        val dto = service().status(user, 42L)

        assertThat(dto.address).isEqualTo("0xdeposit")
        assertThat(dto.state).isEqualTo(CryptoDepositIntentState.AWAITING)
    }

    // ------------------------------------------------------------- attachment

    private fun stubOpenIntent(found: CryptoDepositIntent?) {
        given(
            cryptoDepositIntentRepository.findFirstByUserIdAndNetworkAndTokenAndStatusAndExpiresAtAfter(
                anyLong(),
                nn(any(CryptoNetwork::class.java)),
                nn(any(CryptoToken::class.java)),
                nn(any(CryptoDepositIntentStatus::class.java)),
                nn(any(Date::class.java)),
            ),
        ).willReturn(found)
    }

    @Test
    fun `a transfer inside the window is matched to the open request`() {
        val open = intent()
        stubOpenIntent(open)

        assertThat(service().attach(deposit("25.00")).intent).isSameAs(open)
    }

    @Test
    fun `a transfer matching no request is handed back untouched`() {
        // The ordinary case, and it must stay ordinary: it is credited the same.
        stubOpenIntent(null)

        val incoming = deposit("25.00")

        assertThat(service().attach(incoming)).isSameAs(incoming)
        assertThat(service().attach(incoming).intent).isNull()
    }

    @Test
    fun `matching never writes to the request`() {
        // The intent row belongs to the HTTP path; the monitor only reads it.
        stubOpenIntent(intent())

        service().attach(deposit("25.00"))

        verify(cryptoDepositIntentRepository, never()).save(nn(any(CryptoDepositIntent::class.java)))
        verify(cryptoDepositIntentRepository, never()).saveAndFlush(nn(any(CryptoDepositIntent::class.java)))
    }

    @Test
    fun `matching asks only for an open request that has not lapsed`() {
        stubOpenIntent(null)

        service().attach(deposit("25.00"))

        val status = ArgumentCaptor.forClass(CryptoDepositIntentStatus::class.java)
        val token = ArgumentCaptor.forClass(CryptoToken::class.java)

        verify(cryptoDepositIntentRepository).findFirstByUserIdAndNetworkAndTokenAndStatusAndExpiresAtAfter(
            anyLong(),
            nn(any(CryptoNetwork::class.java)),
            nn(token.capture()),
            nn(status.capture()),
            nn(any(Date::class.java)),
        )

        // The token filter is what keeps USDC off a USDT request; the status and
        // expiry filters are what keep a cancelled or lapsed one out.
        assertThat(status.value).isEqualTo(CryptoDepositIntentStatus.OPEN)
        assertThat(token.value).isEqualTo(CryptoToken.USDT)
    }

    @Test
    fun `a matched transfer keeps its request through every later transition`() {
        // `CryptoDeposit.copy` is a hand-written full rebuild: a field left out
        // of it is dropped on the next monitor tick, which is exactly when the
        // wizard is watching.
        val open = intent()
        val attached = deposit("25.00", CryptoDepositStatus.DETECTED, attached = open)

        val confirmed = attached.copy(status = CryptoDepositStatus.CONFIRMED, confirmations = 12)
        val credited = confirmed.copy(status = CryptoDepositStatus.CREDITED)
        val swept = credited.copy(status = CryptoDepositStatus.SWEPT, sweepTxHash = "0xsweep")

        assertThat(swept.intent).isSameAs(open)
    }
}
