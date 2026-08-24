package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.Date
import java.util.Optional

/**
 * Posting and settling the good-faith bond.
 *
 * The release rule is not a design choice made here — the client already
 * promises "$20, returned when you retire with accuracy ≥ 70%" in writing, and
 * these tests are what keep the code and that sentence together.
 */
class ModeratorBondServiceTest {
    private val bondRepository = mock(ModeratorBondRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val props = TribunalModeratorProperties()

    private val service =
        ModeratorBondService(
            bondRepository,
            userRepository,
            moneyService,
            moderatorService,
            voteRepository,
            caseRepository,
            props,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val moderator =
        User(
            id = 1L,
            email = "m@example.com",
            nickname = "mod",
            roles = listOf(UserRole.USER, UserRole.MODERATOR),
        )

    private fun heldBond() =
        ModeratorBond(
            id = 5L,
            userId = 1L,
            amountUsd = BigDecimal("20.00"),
            state = ModeratorBondState.HELD,
            postedAt = Date.from(Instant.now().minusSeconds(3600)),
        )

    private fun stub(bond: ModeratorBond? = null, accuracy: Int? = null, unsealedOnOpenCase: Boolean = false) {
        given(userRepository.findById(1L)).willReturn(Optional.of(moderator))
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.getArgument(0) }
        given(bondRepository.findByUserId(1L)).willReturn(bond)
        given(bondRepository.save(nn(any(ModeratorBond::class.java)))).willAnswer { it.getArgument(0) }
        given(moderatorService.accuracyPct("mod")).willReturn(accuracy)
        given(voteRepository.findAllByReviewerNickname("mod")).willReturn(
            if (unsealedOnOpenCase) {
                listOf(TribunalVote(id = 1L, caseId = 9L, reviewerNickname = "mod"))
            } else {
                emptyList()
            },
        )
        given(caseRepository.findAllById(nn(any()))).willReturn(
            listOf(
                TribunalCase(
                    id = 9L,
                    type = TribunalCaseType.ENGINE_ASSISTANCE,
                    accusedNickname = "x",
                    status = CaseStatus.OPEN,
                ),
            ),
        )
    }

    @Test
    fun `posting escrows the published amount on the moderator's own balance`() {
        stub()

        val dto = service.post(1L)

        verify(moneyService).reserve(
            nn(any(User::class.java)),
            nn(eq(MoneyService.REF_MODERATOR_BOND)),
            nn(eq("1")),
            nn(eq(BigDecimal("20.00"))),
        )
        assertThat(dto.heldUsd).isEqualByComparingTo("20.00")
        assertThat(dto.requiredUsd).isEqualByComparingTo("20.00")
        assertThat(dto.returnAccuracyPct).isEqualTo(70)
    }

    @Test
    fun `posting twice moves no money the second time`() {
        stub(bond = heldBond())

        service.post(1L)

        verify(moneyService, never()).reserve(
            nn(any(User::class.java)),
            anyString(),
            anyString(),
            nn(any(BigDecimal::class.java)),
        )
    }

    @Test
    fun `a balance that cannot cover it gets a code, not a bare refusal`() {
        stub()
        willThrow(ApiException(HttpStatus.BAD_REQUEST, "Not enough money"))
            .given(moneyService)
            .reserve(nn(any(User::class.java)), anyString(), anyString(), nn(any(BigDecimal::class.java)))

        assertThatThrownBy { service.post(1L) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                // So the client can offer a deposit rather than a shrug.
                assertThat(it.code).isEqualTo(ApiErrorCode.BOND_INSUFFICIENT_FUNDS)
            }
    }

    @Test
    fun `retiring at exactly the published floor returns the bond in full`() {
        stub(bond = heldBond(), accuracy = 70)

        val dto = service.retire(1L)

        verify(moneyService).cancelReserve(1L, MoneyService.REF_MODERATOR_BOND, "1")
        assertThat(dto.state).isEqualTo(ModeratorBondState.RETURNED)
        assertThat(dto.heldUsd).isEqualByComparingTo("0")
    }

    @Test
    fun `one point below it, the bond is kept`() {
        stub(bond = heldBond(), accuracy = 69)

        val dto = service.retire(1L)

        verify(moneyService).settlePot(
            nn(eq(MoneyService.REF_MODERATOR_BOND)),
            nn(eq("1")),
            nn(eq(mapOf(1L to BigDecimal("20.00")))),
            nn(eq(emptyMap())),
            nn(eq(BalanceTxType.MODERATOR_BOND_SLASHED)),
            nn(eq(BalanceTxType.MODERATOR_BOND_SLASHED)),
            nn(any()),
        )
        assertThat(dto.state).isEqualTo(ModeratorBondState.SLASHED)
    }

    @Test
    fun `never having been judged returns it, rather than failing an unset bar`() {
        stub(bond = heldBond(), accuracy = null)

        val dto = service.retire(1L)

        verify(moneyService).cancelReserve(1L, MoneyService.REF_MODERATOR_BOND, "1")
        assertThat(dto.state).isEqualTo(ModeratorBondState.RETURNED)
    }

    @Test
    fun `retiring drops the role`() {
        stub(bond = heldBond(), accuracy = 90)

        service.retire(1L)

        val saved = org.mockito.ArgumentCaptor.forClass(User::class.java)

        verify(userRepository).save(nn(saved.capture()))
        assertThat(saved.value.roles).doesNotContain(UserRole.MODERATOR)
    }

    @Test
    fun `retiring mid-panel is refused, because that is how a case times out`() {
        stub(bond = heldBond(), accuracy = 90, unsealedOnOpenCase = true)

        assertThatThrownBy { service.retire(1L) }.hasMessageContaining("Seal your vote")

        verify(userRepository, never()).save(nn(any(User::class.java)))
        verify(moneyService, never()).cancelReserve(anyLong(), anyString(), anyString())
    }

    @Test
    fun `held is zero once the bond has been settled`() {
        stub(bond = heldBond().copy(state = ModeratorBondState.RETURNED, settledAt = Date()))

        assertThat(service.heldUsd(1L)).isEqualByComparingTo("0")
        assertThat(service.state(1L).state).isEqualTo(ModeratorBondState.RETURNED)
    }
}
