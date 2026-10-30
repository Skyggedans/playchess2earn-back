package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

/**
 * The fine a confirmed case charges, and the reviewers it pays (EG-667).
 *
 * The screen has promised in writing since it shipped that "Moderators earn a
 * share of confirmed-case fines", and the mockup prints the figure on the
 * moderator's own card. Until this service there was no fine and no pool: a
 * guilty verdict clawed back exactly what it paid the victim — often less — and
 * the five people who read the evidence worked for nothing.
 *
 * The rule the owner set (2026-10-30): the fine rides on top of the clawback, so
 * the victim is made whole first and the panel is paid out of what is still
 * there; and only the reviewers whose sealed vote matched the verdict are paid,
 * which is the same rule reviewer accuracy is already scored on.
 */
class ModeratorFeeServiceTest {
    private val moneyService = mock(MoneyService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val refundRepository = mock(FairPlayRefundRepository::class.java)

    private val props = TribunalModeratorProperties(finePct = 20)

    private val service =
        ModeratorFeeService(
            moneyService,
            userRepository,
            refundRepository,
            props,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val caseId = 1531L

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    private val cheat = user(9L, "cheat")
    private val victim = user(7L, "victim")

    /** Four reviewers who called it, one who did not, one who stood aside. */
    private val mod1 = user(11L, "mod1")
    private val mod2 = user(12L, "mod2")
    private val mod3 = user(13L, "mod3")
    private val mod4 = user(14L, "mod4")
    private val dissenter = user(15L, "dissenter")
    private val abstainer = user(16L, "abstainer")

    private fun vote(
        nickname: String,
        choice: VoteChoice? = VoteChoice.GUILTY,
        sealed: Boolean = true,
    ) = TribunalVote(
        id = nickname.hashCode().toLong(),
        caseId = caseId,
        reviewerNickname = nickname,
        vote = choice,
        rationale = "The evidence carries.",
        sealedAt = if (sealed) Date() else null,
    )

    private fun refund(
        stake: BigDecimal = BigDecimal("10.00"),
        fineCollected: BigDecimal = BigDecimal.ZERO,
        fineReturnedAt: Date? = null,
    ) = FairPlayRefund(
        id = 1L,
        caseId = caseId,
        gameId = "g1",
        victim = victim,
        offenderUserId = 9L,
        stakeAmount = stake,
        feeAmount = BigDecimal("0.50"),
        refundedAmount = stake.add(BigDecimal("0.50")),
        clawedBackAmount = stake,
        platformCoveredAmount = BigDecimal("0.50"),
        paidAt = Date(),
        fineCollectedAmount = fineCollected,
        fineReturnedAt = fineReturnedAt,
    )

    private fun knows(vararg users: User) {
        given(userRepository.findByNickname(anyString())).willReturn(null)
        users.forEach { given(userRepository.findByNickname(it.nickname)).willReturn(it) }
        given(userRepository.findById(9L)).willReturn(Optional.of(cheat))
    }

    private fun collects(amount: String) {
        given(
            moneyService.debitUpTo(
                nn(any(User::class.java)),
                nn(any(BigDecimal::class.java)),
                nn(eq(BalanceTxType.FAIRPLAY_FINE)),
                anyString(),
                anyString(),
            ),
        ).willReturn(BigDecimal(amount))
    }

    private fun creditsOf(type: BalanceTxType): List<Pair<Long, BigDecimal>> {
        val who = ArgumentCaptor.forClass(User::class.java)
        val much = ArgumentCaptor.forClass(BigDecimal::class.java)

        verify(moneyService, org.mockito.Mockito.atLeast(0)).credit(
            nn(who.capture()),
            nn(much.capture()),
            nn(eq(type)),
            anyString(),
            anyString(),
        )

        return who.allValues.map { it.id!! }.zip(much.allValues)
    }

    @Test
    fun `the fine is a share of the stake, split between the reviewers who called it`() {
        knows(mod1, mod2, mod3, mod4, dissenter, abstainer)
        collects("2.00")

        val collected =
            service.payPanel(
                refund = refund(),
                votes =
                    listOf(
                        vote("mod1"),
                        vote("mod2"),
                        vote("mod3"),
                        vote("mod4"),
                        vote("dissenter", VoteChoice.NOT_GUILTY),
                        vote("abstainer", VoteChoice.ABSTAIN),
                    ),
                verdict = Verdict.GUILTY,
            )

        // 20% of a $10 stake, four ways.
        assertThat(collected).isEqualByComparingTo("2.00")
        assertThat(creditsOf(BalanceTxType.MODERATOR_FEE))
            .containsExactlyInAnyOrder(
                11L to BigDecimal("0.50"),
                12L to BigDecimal("0.50"),
                13L to BigDecimal("0.50"),
                14L to BigDecimal("0.50"),
            )
    }

    @Test
    fun `the fine is charged to the convicted account, under the case, after the clawback`() {
        knows(mod1, mod2, mod3, mod4)
        collects("2.00")

        service.payPanel(
            refund = refund(),
            votes = listOf(vote("mod1"), vote("mod2"), vote("mod3"), vote("mod4")),
            verdict = Verdict.GUILTY,
        )

        // debitUpTo, not debit: by the time a panel decides, the money may be
        // gone — and the victim's refund has already taken what there was.
        verify(moneyService).debitUpTo(
            nn(eq(cheat)),
            nn(eq(BigDecimal("2.00"))),
            nn(eq(BalanceTxType.FAIRPLAY_FINE)),
            nn(eq(MoneyService.REF_TRIBUNAL_CASE)),
            nn(eq(caseId.toString())),
        )
    }

    @Test
    fun `a reviewer who voted against the verdict, abstained or never sealed is not paid`() {
        knows(mod1, dissenter, abstainer)
        collects("2.00")

        service.payPanel(
            refund = refund(),
            votes =
                listOf(
                    vote("mod1"),
                    vote("dissenter", VoteChoice.NOT_GUILTY),
                    vote("abstainer", VoteChoice.ABSTAIN),
                    vote("mod2", sealed = false),
                ),
            verdict = Verdict.GUILTY,
        )

        assertThat(creditsOf(BalanceTxType.MODERATOR_FEE)).containsExactly(11L to BigDecimal("2.00"))
    }

    @Test
    fun `a convicted account with less than the fine pays what it has, and that is what is split`() {
        knows(mod1, mod2, mod3, mod4)
        collects("0.80")

        val collected =
            service.payPanel(
                refund = refund(),
                votes = listOf(vote("mod1"), vote("mod2"), vote("mod3"), vote("mod4")),
                verdict = Verdict.GUILTY,
            )

        assertThat(collected).isEqualByComparingTo("0.80")
        assertThat(creditsOf(BalanceTxType.MODERATOR_FEE).map { it.second })
            .allSatisfy { assertThat(it).isEqualByComparingTo("0.20") }
    }

    @Test
    fun `an account with nothing left pays nothing and the panel earns nothing for the case`() {
        knows(mod1, mod2, mod3, mod4)
        collects("0.00")

        val collected =
            service.payPanel(
                refund = refund(),
                votes = listOf(vote("mod1"), vote("mod2"), vote("mod3"), vote("mod4")),
                verdict = Verdict.GUILTY,
            )

        assertThat(collected).isEqualByComparingTo("0.00")
        verify(moneyService, never()).credit(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.MODERATOR_FEE)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `a reviewer name that belongs to no account is skipped, and the rest split the fine`() {
        // The e2e seed and cases from before the reviewer pool was real both
        // carry names nobody answers to.
        knows(mod1, mod2)
        collects("2.00")

        service.payPanel(
            refund = refund(),
            votes =
                listOf(
                    vote("mod1"),
                    vote("mod2"),
                    vote("ghost1"),
                    vote("ghost2"),
                ),
            verdict = Verdict.GUILTY,
        )

        assertThat(creditsOf(BalanceTxType.MODERATOR_FEE))
            .containsExactlyInAnyOrder(11L to BigDecimal("1.00"), 12L to BigDecimal("1.00"))
    }

    @Test
    fun `a panel of names that belong to nobody is never charged a fine at all`() {
        knows()
        collects("2.00")

        val collected =
            service.payPanel(
                refund = refund(),
                votes = listOf(vote("ghost1"), vote("ghost2")),
                verdict = Verdict.GUILTY,
            )

        // No payee, no pool: taking money off the convicted account to credit
        // nobody would be the platform fining a player for its own benefit.
        assertThat(collected).isEqualByComparingTo("0.00")
        verify(moneyService, never()).debitUpTo(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.FAIRPLAY_FINE)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `a case with nothing staked on it charges no fine`() {
        knows(mod1, mod2, mod3, mod4)

        val collected =
            service.payPanel(
                refund = refund(stake = BigDecimal.ZERO),
                votes = listOf(vote("mod1"), vote("mod2"), vote("mod3"), vote("mod4")),
                verdict = Verdict.GUILTY,
            )

        assertThat(collected).isEqualByComparingTo("0.00")
        verify(moneyService, never()).debitUpTo(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.FAIRPLAY_FINE)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `cents that cannot be split evenly are never charged in the first place`() {
        // 20% of $0.55 is $0.11; three ways that is $0.03 each, and the two
        // cents that would round away are left on the convicted account rather
        // than taken for the house.
        knows(mod1, mod2, mod3)
        collects("0.09")

        service.payPanel(
            refund = refund(stake = BigDecimal("0.55")),
            votes = listOf(vote("mod1"), vote("mod2"), vote("mod3")),
            verdict = Verdict.GUILTY,
        )

        verify(moneyService).debitUpTo(
            nn(eq(cheat)),
            nn(eq(BigDecimal("0.09"))),
            nn(eq(BalanceTxType.FAIRPLAY_FINE)),
            anyString(),
            anyString(),
        )
        assertThat(creditsOf(BalanceTxType.MODERATOR_FEE).map { it.second })
            .allSatisfy { assertThat(it).isEqualByComparingTo("0.03") }
    }

    @Test
    fun `what was collected is written onto the refund, so an overturn can give it back`() {
        knows(mod1, mod2, mod3, mod4)
        collects("1.60")

        service.payPanel(
            refund = refund(),
            votes = listOf(vote("mod1"), vote("mod2"), vote("mod3"), vote("mod4")),
            verdict = Verdict.GUILTY,
        )

        verify(refundRepository).recordFineCollected(caseId, BigDecimal("1.60"))
    }

    @Test
    fun `an overturned verdict gives the fine back and leaves the reviewers' fees alone`() {
        given(userRepository.findById(9L)).willReturn(Optional.of(cheat))
        given(refundRepository.markFineReturned(nn(eq(caseId)), nn(any(Date::class.java)))).willReturn(1)

        val returned = service.returnFine(refund(fineCollected = BigDecimal("2.00")), Date())

        assertThat(returned).isEqualByComparingTo("2.00")
        verify(moneyService).credit(
            nn(eq(cheat)),
            nn(eq(BigDecimal("2.00"))),
            nn(eq(BalanceTxType.FAIRPLAY_FINE_RETURN)),
            nn(eq(MoneyService.REF_TRIBUNAL_CASE)),
            nn(eq(caseId.toString())),
        )
        // The panel read the evidence and voted; the platform carries its own
        // mistake, exactly as EG-571 decided for the clawback.
        verify(moneyService, never()).debitUpTo(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.MODERATOR_FEE)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `a fine the database says is already back is not given back twice`() {
        given(userRepository.findById(9L)).willReturn(Optional.of(cheat))
        given(refundRepository.markFineReturned(nn(eq(caseId)), nn(any(Date::class.java)))).willReturn(0)

        val returned = service.returnFine(refund(fineCollected = BigDecimal("2.00")), Date())

        assertThat(returned).isEqualByComparingTo("0.00")
        verify(moneyService, never()).credit(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.FAIRPLAY_FINE_RETURN)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `a verdict that collected no fine has nothing to give back and stamps nothing`() {
        val returned = service.returnFine(refund(), Date())

        assertThat(returned).isEqualByComparingTo("0.00")
        verify(refundRepository, never()).markFineReturned(anyLong(), nn(any(Date::class.java)))
        verify(moneyService, never()).credit(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.FAIRPLAY_FINE_RETURN)),
            anyString(),
            anyString(),
        )
    }

    @Test
    fun `a fine already given back once is not stamped again`() {
        val returned = service.returnFine(refund(fineCollected = BigDecimal("2.00"), fineReturnedAt = Date()), Date())

        assertThat(returned).isEqualByComparingTo("0.00")
        verify(refundRepository, never()).markFineReturned(anyLong(), nn(any(Date::class.java)))
    }

    @Test
    fun `a panel paid twice for one case is the refund row's job to prevent, not a second debit`() {
        // The fine rides inside the verdict's transaction, immediately after the
        // refund row whose UNIQUE case_id is what makes a verdict impossible to
        // pay out twice (EG-531 serialises resolution on top of that). This test
        // pins the arrangement: one call, one debit.
        knows(mod1, mod2, mod3, mod4)
        collects("2.00")

        val votes = listOf(vote("mod1"), vote("mod2"), vote("mod3"), vote("mod4"))

        service.payPanel(refund = refund(), votes = votes, verdict = Verdict.GUILTY)

        verify(moneyService, times(1)).debitUpTo(
            nn(any(User::class.java)),
            nn(any(BigDecimal::class.java)),
            nn(eq(BalanceTxType.FAIRPLAY_FINE)),
            anyString(),
            anyString(),
        )
    }
}
