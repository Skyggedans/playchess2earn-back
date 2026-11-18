package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.chat.ChatModerationService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.event.TribunalAppealDecidedEvent
import com.playchess2earn.chess.shared.event.TribunalVerdictEvent
import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.util.Date
import java.util.Optional

/**
 * Cases nobody finishes.
 *
 * `closes_at` was written at open and read by nothing, so a case missing one of
 * five votes stayed OPEN for good — and with it the payout hold on the accused.
 * ESCALATED was the same dead end from the other direction. These pin the sweep
 * that closes both, and the three downstream things that must not be fooled by a
 * verdict the clock produced.
 */
class TribunalTimeoutTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)

    @BeforeEach
    fun lockedReadsAnswerAsFindByIdDoes() {
        // A vote and the sweep read the case under its row lock (EG-531); the
        // stubs here name findById, and the lock reads what it would.
        given(caseRepository.findByIdForUpdate(anyLong())).willAnswer { caseRepository.findById(it.arguments[0] as Long).orElse(null) }
    }

    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val reputationService = mock(ReputationService::class.java)
    private val accountLockService = mock(AccountLockService::class.java)
    private val chatMuteService = mock(ChatMuteService::class.java)
    private val chatModerationService = mock(ChatModerationService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val props = TribunalProperties()
    private val moderatorFeeService = mock(ModeratorFeeService::class.java)
    private val appealPolicy = TribunalAppealPolicy(caseRepository, props)
    private val fairPlayRefundService = mock(FairPlayRefundService::class.java)
    private val roundAnnulmentService = mock(RoundAnnulmentService::class.java)

    private val service =
        TribunalService(
            caseRepository,
            voteRepository,
            moderatorService,
            userRepository,
            gameRepository,
            reputationService,
            accountLockService,
            chatMuteService,
            chatModerationService,
            eventPublisher,
            appealPolicy,
            fairPlayRefundService,
            moderatorFeeService,
            roundAnnulmentService,
            props,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun openCase(
        status: CaseStatus = CaseStatus.OPEN,
        type: TribunalCaseType = TribunalCaseType.ENGINE_ASSISTANCE,
    ) = TribunalCase(
        id = 1L,
        gameId = "g1",
        type = type,
        accusedNickname = "accused",
        status = status,
        closesAt = Date(System.currentTimeMillis() - 1_000),
    )

    private fun sealed(
        nickname: String,
        choice: VoteChoice,
    ) = TribunalVote(caseId = 1L, reviewerNickname = nickname, vote = choice, sealedAt = Date())

    private fun accusedUser() = User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    private fun givenTimedOut(
        case: TribunalCase = openCase(),
        vararg votes: TribunalVote,
    ) {
        given(caseRepository.findById(1L)).willReturn(Optional.of(case))
        given(voteRepository.findAllByCaseId(1L)).willReturn(votes.toList())
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())
    }

    private fun savedCase(): TribunalCase {
        val captor = ArgumentCaptor.forClass(TribunalCase::class.java)

        verify(caseRepository, times(1)).save(nn(captor.capture()))

        return captor.value
    }

    // ------------------------------------------------------------- selection

    @Test
    fun `the sweep picks up open cases past their term and escalations past the grace`() {
        given(caseRepository.findIdsByStatusAndClosesAtBefore(nn(any(CaseStatus::class.java)), nn(any(Date::class.java))))
            .willReturn(listOf(1L, 2L))
        given(caseRepository.findIdsByStatusAndResolvedAtBefore(nn(any(CaseStatus::class.java)), nn(any(Date::class.java))))
            .willReturn(listOf(3L))

        assertThat(service.timedOutCaseIds(Date())).containsExactly(1L, 2L, 3L)
    }

    /**
     * The fifth vote can land between the scan and the transaction. The re-read
     * inside [TribunalService.resolveOnTimeout] is what stops a second verdict
     * being stamped over a real one.
     */
    @Test
    fun `a case that resolved between the scan and the transaction is skipped`() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCase(status = CaseStatus.RESOLVED)))

        assertThat(service.resolveOnTimeout(1L)).isFalse()

        verify(caseRepository, never()).save(nn(any(TribunalCase::class.java)))
    }

    @Test
    fun `a case that vanished between the scan and the transaction is skipped`() {
        given(caseRepository.findById(1L)).willReturn(Optional.empty())

        assertThat(service.resolveOnTimeout(1L)).isFalse()
    }

    // --------------------------------------------------------------- verdict

    @Test
    fun `a case with four guilty votes at timeout resolves guilty`() {
        givenTimedOut(
            votes = arrayOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.GUILTY),
            ),
        )

        assertThat(service.resolveOnTimeout(1L)).isTrue()

        val saved = savedCase()

        assertThat(saved.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(saved.verdict).isEqualTo(Verdict.GUILTY)
    }

    /**
     * The burden is on the accusation. Three of five is not the threshold, and
     * reviewers not turning up is not evidence.
     */
    @Test
    fun `a three-two split at timeout resolves not guilty`() {
        givenTimedOut(
            votes = arrayOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.NOT_GUILTY),
                sealed("m5", VoteChoice.NOT_GUILTY),
            ),
        )

        service.resolveOnTimeout(1L)

        assertThat(savedCase().verdict).isEqualTo(Verdict.NOT_GUILTY)
    }

    @Test
    fun `a case nobody voted on at all resolves not guilty`() {
        givenTimedOut()

        service.resolveOnTimeout(1L)

        val saved = savedCase()

        assertThat(saved.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(saved.verdict).isEqualTo(Verdict.NOT_GUILTY)
        verify(accountLockService, never()).lock(anyLong(), nn(anyString()), anyLong(), nn(any(Date::class.java)), nn(any(AccountLockKind::class.java)))
    }

    @Test
    fun `an escalated case is drained to not guilty`() {
        givenTimedOut(
            case = openCase(status = CaseStatus.ESCALATED),
            votes = arrayOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.NOT_GUILTY),
                sealed("m4", VoteChoice.NOT_GUILTY),
                sealed("m5", VoteChoice.ABSTAIN),
            ),
        )

        assertThat(service.resolveOnTimeout(1L)).isTrue()

        val saved = savedCase()

        assertThat(saved.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(saved.verdict).isEqualTo(Verdict.NOT_GUILTY)
    }

    @Test
    fun `a timed-out resolution is marked timed out`() {
        givenTimedOut(votes = arrayOf(sealed("m1", VoteChoice.GUILTY)))

        service.resolveOnTimeout(1L)

        assertThat(savedCase().timedOut).isTrue()
    }

    @Test
    fun `a timed-out guilty verdict still locks and penalizes`() {
        givenTimedOut(
            votes = arrayOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.GUILTY),
            ),
        )

        service.resolveOnTimeout(1L)

        // The panel DID carry the accusation; only the fifth reviewer is missing.
        verify(accountLockService).lock(7L, "Engine assistance confirmed by Tribunal", 1L, null, AccountLockKind.FREEZE)
        verify(reputationService).applyEvent(
            7L,
            -40,
            "Engine assistance confirmed by Tribunal",
            ReputationSource.TRIBUNAL,
            1L,
            null,
        )
    }

    @Test
    fun `a timed-out resolution still publishes the verdict event`() {
        givenTimedOut(votes = arrayOf(sealed("m1", VoteChoice.NOT_GUILTY)))

        service.resolveOnTimeout(1L)

        val event = ArgumentCaptor.forClass(TribunalVerdictEvent::class.java)

        verify(eventPublisher).publishEvent(nn(event.capture()))
        assertThat(event.value.guilty).isFalse()
    }

    // --------------------------------------------------------------- appeals

    private fun timedOutAppeal(vararg votes: TribunalVote) {
        val appeal =
            TribunalCase(
                id = 1L,
                type = TribunalCaseType.ENGINE_ASSISTANCE,
                accusedNickname = "accused",
                status = CaseStatus.OPEN,
                appealOfCaseId = 9L,
                closesAt = Date(System.currentTimeMillis() - 1_000),
            )

        given(caseRepository.findById(1L)).willReturn(Optional.of(appeal))
        given(voteRepository.findAllByCaseId(1L)).willReturn(votes.toList())
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())
    }

    /**
     * No extra branch makes this true: "not enough votes to overturn" is the same
     * answer whether the panel disagreed or never showed up.
     */
    @Test
    fun `an appeal that times out leaves the verdict standing`() {
        timedOutAppeal(sealed("n1", VoteChoice.NOT_GUILTY), sealed("n2", VoteChoice.NOT_GUILTY))

        service.resolveOnTimeout(1L)

        val saved = savedCase()

        assertThat(saved.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(saved.verdict).isEqualTo(Verdict.GUILTY)
        assertThat(saved.penaltySummary).isEqualTo("Original verdict stands")
        assertThat(saved.timedOut).isTrue()
    }

    @Test
    fun `an appeal that times out applies no penalty and lifts nothing`() {
        timedOutAppeal(sealed("n1", VoteChoice.NOT_GUILTY))

        service.resolveOnTimeout(1L)

        verify(accountLockService, never()).lock(anyLong(), nn(anyString()), anyLong(), nn(any(Date::class.java)), nn(any(AccountLockKind::class.java)))
        verify(accountLockService, never()).lift(anyLong(), nn(anyString()))
        verify(reputationService, never()).applyEvent(
            anyLong(),
            org.mockito.ArgumentMatchers.anyInt(),
            nn(anyString()),
            nn(any(ReputationSource::class.java)),
            anyLong(),
            anyString(),
        )
    }

    @Test
    fun `an appeal that times out still tells the appellant`() {
        timedOutAppeal(sealed("n1", VoteChoice.NOT_GUILTY))

        service.resolveOnTimeout(1L)

        val event = ArgumentCaptor.forClass(TribunalAppealDecidedEvent::class.java)

        verify(eventPublisher).publishEvent(nn(event.capture()))
        assertThat(event.value.overturned).isFalse()
    }
}
