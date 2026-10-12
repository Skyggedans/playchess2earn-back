package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.math.BigDecimal
import java.util.Date

class CryptoWithdrawalConfirmationServiceTest {
    private val repository = mock(CryptoWithdrawalConfirmationRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val passwordEncoder = BCryptPasswordEncoder(4)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "someone@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private val properties =
        CryptoProperties(
            withdrawal =
                CryptoProperties.Withdrawal(
                    confirmation = CryptoProperties.Confirmation(enabled = true),
                ),
        )

    private val service =
        CryptoWithdrawalConfirmationService(repository, properties, passwordEncoder, eventPublisher)

    private fun request(
        amount: String = "50",
        toAddress: String = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
        network: CryptoNetwork = CryptoNetwork.ETH,
        token: CryptoToken = CryptoToken.USDT,
    ) = CryptoWithdrawalRequestDto(
        network = network,
        token = token,
        toAddress = toAddress,
        amount = BigDecimal(amount),
    )

    /** Issues a code and hands back both it and the row that was written. */
    private fun issued(dto: CryptoWithdrawalRequestDto = request()): Pair<String, CryptoWithdrawalConfirmation> {
        val saved = ArgumentCaptor.forClass(CryptoWithdrawalConfirmation::class.java)
        val email = ArgumentCaptor.forClass(SendEmailEvent::class.java)

        service.issue(user, dto)

        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(nn(saved.capture()))
        org.mockito.Mockito.verify(eventPublisher).publishEvent(nn(email.capture()))

        return email.value.email.variables["code"] as String to saved.value
    }

    private fun live(challenge: CryptoWithdrawalConfirmation) {
        given(repository.findFirstByUserIdAndConsumedAtIsNull(anyLong())).willReturn(challenge)
    }

    @BeforeEach
    fun setUp() {
        given(repository.save(nn(any(CryptoWithdrawalConfirmation::class.java))))
            .willAnswer { it.getArgument<CryptoWithdrawalConfirmation>(0) }
        given(repository.countByUserIdAndCreatedAtAfter(anyLong(), nn(any(Date::class.java)))).willReturn(0L)
    }

    @Test
    fun `the code is never stored in plain text`() {
        // Six digits is twenty bits. An unsalted digest of one is a lookup
        // table, and a database dump would hand over every live code.
        val (code, saved) = issued()

        assertThat(saved.codeHash).doesNotContain(code)
        assertThat(passwordEncoder.matches(code, saved.codeHash)).isTrue()
    }

    @Test
    fun `the destination is never stored, only a digest of it`() {
        val address = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"
        val (_, saved) = issued(request(toAddress = address))

        assertThat(saved.requestHash).doesNotContain(address)
        assertThat(saved.toString()).doesNotContain(address)
    }

    @Test
    fun `the caller is told where the code went without being told the address`() {
        val dto = service.issue(user, request())

        assertThat(dto.sentTo).doesNotContain("someone@example.com")
        assertThat(dto.sentTo).endsWith("@example.com")
        assertThat(dto.toString()).doesNotContain("@example.com")
    }

    @Test
    fun `the code opens the withdrawal it was issued for`() {
        val (code, saved) = issued()

        live(saved)

        service.verifyAndConsume(user, request(), code)
    }

    @Test
    fun `the code does not open a different amount`() {
        // The attack this closes: a code read off an e-mail saying "$50 to
        // 0x71C7…976F" must not send $900 anywhere.
        val (code, saved) = issued()

        live(saved)

        assertThatThrownBy { service.verifyAndConsume(user, request(amount = "900"), code) }
            .isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `the code does not open a different address`() {
        val (code, saved) = issued()

        live(saved)

        assertThatThrownBy {
            service.verifyAndConsume(
                user,
                request(toAddress = "0x0000000000000000000000000000000000000001"),
                code,
            )
        }.isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `the code does not open a different chain or token`() {
        val (code, saved) = issued()

        live(saved)

        assertThatThrownBy { service.verifyAndConsume(user, request(token = CryptoToken.USDC), code) }
            .isInstanceOf(CodedApiException::class.java)
    }

    @Test
    fun `fifty and fifty point zero zero are the same withdrawal`() {
        // Otherwise a client that formats its own amount is told its own code
        // is wrong, for a difference that is not one.
        val (code, saved) = issued(request(amount = "50"))

        live(saved)

        service.verifyAndConsume(user, request(amount = "50.00"), code)
    }

    @Test
    fun `an address in a different alphabet is the same withdrawal`() {
        // Tron addresses reach us as Base58 or as hex depending on where the
        // client got them; both name the same destination.
        val base58 = "TWer2Ygk5TEheHp3TPuYeqxmB6SsGZmaL6"
        val dto = request(toAddress = base58, network = CryptoNetwork.TRX)
        val (code, saved) = issued(dto)

        live(saved)

        val normalized = CryptoAddressNormalizer.normalize(CryptoNetwork.TRX, base58)

        assertThat(normalized).isNotNull()

        service.verifyAndConsume(user, request(toAddress = normalized!!, network = CryptoNetwork.TRX), code)
    }

    @Test
    fun `a code works exactly once`() {
        val (code, saved) = issued()
        val captor = ArgumentCaptor.forClass(CryptoWithdrawalConfirmation::class.java)

        live(saved)
        service.verifyAndConsume(user, request(), code)

        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(nn(captor.capture()))

        assertThat(captor.value.consumedAt).isNotNull()
    }

    @Test
    fun `an expired code is refused as expired, not as wrong`() {
        // The ways out differ: an expired code has a one-click remedy that a
        // bogus one does not, so collapsing them shows the wrong screen.
        val (code, saved) = issued()

        live(
            CryptoWithdrawalConfirmation(
                id = saved.id,
                user = user,
                codeHash = saved.codeHash,
                requestHash = saved.requestHash,
                amountUsd = saved.amountUsd,
                expiresAt = Date(System.currentTimeMillis() - 1000),
            ),
        )

        assertThatThrownBy { service.verifyAndConsume(user, request(), code) }
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.WITHDRAWAL_CODE_EXPIRED)
    }

    @Test
    fun `a missing code is refused as missing`() {
        assertThatThrownBy { service.verifyAndConsume(user, request(), null) }
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.WITHDRAWAL_CODE_REQUIRED)
    }

    @Test
    fun `every wrong guess is counted, and the last one spends the code`() {
        // The counter is the whole reason verifyAndConsume runs in its own
        // transaction: rolled back with the refusal, the attempt limit would
        // silently never work and six digits would be worth brute-forcing.
        val (_, saved) = issued()
        val captor = ArgumentCaptor.forClass(CryptoWithdrawalConfirmation::class.java)

        live(saved)

        assertThatThrownBy { service.verifyAndConsume(user, request(), "000000") }
            .isInstanceOf(CodedApiException::class.java)

        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(nn(captor.capture()))

        assertThat(captor.value.attempts).isEqualTo(1)
        assertThat(captor.value.consumedAt).isNull()

        live(saved.copy(attempts = 4))

        assertThatThrownBy { service.verifyAndConsume(user, request(), "000000") }
            .isInstanceOf(CodedApiException::class.java)

        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeastOnce()).save(nn(captor.capture()))

        assertThat(captor.value.attempts).isEqualTo(5)
        assertThat(captor.value.consumedAt).isNotNull()
    }

    @Test
    fun `asking again too soon is refused rather than served`() {
        given(repository.findFirstByUserIdOrderByCreatedAtDescIdDesc(anyLong()))
            .willReturn(
                CryptoWithdrawalConfirmation(
                    user = user,
                    codeHash = "x",
                    requestHash = "y",
                    amountUsd = BigDecimal.ONE,
                    expiresAt = Date(),
                ).apply { createdAt = Date() },
            )

        assertThatThrownBy { service.issue(user, request()) }
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.WITHDRAWAL_CODE_THROTTLED)
    }

    @Test
    fun `a sixth code in an hour is refused`() {
        given(repository.countByUserIdAndCreatedAtAfter(anyLong(), nn(any(Date::class.java)))).willReturn(5L)

        assertThatThrownBy { service.issue(user, request()) }
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.WITHDRAWAL_CODE_THROTTLED)
    }

    @Test
    fun `asking again supersedes the code already out there`() {
        val existing =
            CryptoWithdrawalConfirmation(
                id = 3L,
                user = user,
                codeHash = "x",
                requestHash = "y",
                amountUsd = BigDecimal.ONE,
                expiresAt = Date(System.currentTimeMillis() + 60_000),
            )

        live(existing)

        val captor = ArgumentCaptor.forClass(CryptoWithdrawalConfirmation::class.java)

        service.issue(user, request())

        org.mockito.Mockito.verify(repository, org.mockito.Mockito.atLeast(2)).save(nn(captor.capture()))

        assertThat(captor.allValues.first { it.id == 3L }.consumedAt).isNotNull()
    }

    @Test
    fun `the e-mail names the amount and part of the address`() {
        // Without that, the binding is invisible and nobody can notice that the
        // screen in front of them is describing a different withdrawal.
        val captor = ArgumentCaptor.forClass(SendEmailEvent::class.java)

        service.issue(user, request(amount = "50"))

        org.mockito.Mockito.verify(eventPublisher).publishEvent(nn(captor.capture()))

        val variables = captor.value.email.variables

        assertThat(variables["amountUsd"]).isEqualTo("50")
        assertThat(variables["maskedAddress"].toString()).startsWith("0x71C7")
        assertThat(variables["maskedAddress"].toString()).doesNotContain("defB751B")
    }
}
