package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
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
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import java.util.Date
import java.util.Optional

class TribunalServiceTest {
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
    private val chatModerationService = mock(com.playchess2earn.chess.chat.ChatModerationService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val props = TribunalProperties() // window 72h, panel 5, threshold 4, rationale 20
    private val moderatorFeeService = mock(ModeratorFeeService::class.java)

    // Real, not a mock: it is pure policy over the (mocked) repository and the
    // real defaulted properties, the same way `props` itself is real here.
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

    private val validRationale = "This clearly proves the violation beyond doubt."

    private fun openCaseEntity(
        type: TribunalCaseType = TribunalCaseType.ENGINE_ASSISTANCE,
        roundNumber: Int? = null,
    ) = TribunalCase(
        id = 1L,
        gameId = "g1",
        roundNumber = roundNumber,
        type = type,
        accusedNickname = "accused",
        status = CaseStatus.OPEN,
    )

    private fun sealed(
        nickname: String,
        choice: VoteChoice,
    ) = TribunalVote(caseId = 1L, reviewerNickname = nickname, vote = choice, sealedAt = Date())

    private fun accusedUser() = User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    @Test
    fun openCaseAssignsFiveReviewersExcludingTheAccusedAndRecentOpponents() {
        given(moderatorService.moderatorNicknames())
            .willReturn(listOf("accused", "opp1", "m1", "m2", "m3", "m4", "m5"))
        given(gameRepository.findOpponentNicknamesSince(nn(anyString()), nn(any(Date::class.java))))
            .willReturn(listOf("opp1"))
        given(caseRepository.save(nn(any(TribunalCase::class.java)))).willReturn(openCaseEntity())
        given(userRepository.findByNickname(nn(anyString()))).willReturn(accusedUser())

        service.openEngineAssistanceCase(gameId = "g1", roundNumber = 1, accusedNickname = "accused", evidence = "94% match", stake = null)

        val votes = ArgumentCaptor.forClass(TribunalVote::class.java)
        verify(voteRepository, times(5)).save(nn(votes.capture()))
        assertThat(votes.allValues.map { it.reviewerNickname })
            .doesNotContain("accused", "opp1")
            .containsExactlyInAnyOrder("m1", "m2", "m3", "m4", "m5")
    }

    @Test
    fun fourGuiltyVotesResolveGuiltyAndApplyTheReputationPenalty() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            listOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.GUILTY),
                sealed("m5", VoteChoice.NOT_GUILTY),
            ),
        )
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(saved.value.verdict).isEqualTo(Verdict.GUILTY)
        // ENGINE_ASSISTANCE penalty, TRIBUNAL source, tied to the case.
        verify(reputationService).applyEvent(
            7L,
            -40,
            "Engine assistance confirmed by Tribunal",
            ReputationSource.TRIBUNAL,
            1L,
            null,
        )
    }

    /** ENGINE_ASSISTANCE is PERMANENT -> a null term. The mockup's red pill. */
    @Test
    fun aGuiltyEngineAssistanceVerdictLocksTheAccountPermanently() {
        givenFourGuiltyVotesOn(TribunalCaseType.ENGINE_ASSISTANCE)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verify(accountLockService).lock(7L, "Engine assistance confirmed by Tribunal", 1L, null, AccountLockKind.FREEZE)
    }

    /** EG-445: the round a cheat won counts nowhere — a verdict takes it out of the score. */
    @Test
    fun aGuiltyEngineAssistanceVerdictTakesTheRoundOfItsCaseOutOfTheScore() {
        givenFourGuiltyVotesOn(TribunalCaseType.ENGINE_ASSISTANCE, roundNumber = 3)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verify(roundAnnulmentService).annulWonBy(1L, "g1", 3, "accused")
    }

    @Test
    fun aGuiltyChatAbuseVerdictLeavesTheScoreAlone() {
        givenFourGuiltyVotesOn(TribunalCaseType.CHAT_ABUSE, roundNumber = 3)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(roundAnnulmentService)
    }

    /** A case opened before cases named their round: no round to guess at. */
    @Test
    fun aGuiltyVerdictOnACaseWithNoRoundTakesNothingOut() {
        givenFourGuiltyVotesOn(TribunalCaseType.ENGINE_ASSISTANCE, roundNumber = null)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(roundAnnulmentService)
    }

    /** MULTI_ACCOUNTING is TEMPORARY -> now + temporaryLockDays. The mockup's amber pill. */
    @Test
    fun aGuiltyMultiAccountingVerdictLocksTheAccountForTheConfiguredTerm() {
        givenFourGuiltyVotesOn(TribunalCaseType.MULTI_ACCOUNTING)

        val before = Date()

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        val until = ArgumentCaptor.forClass(Date::class.java)

        // `reason` is a non-null Kotlin param and eq() returns null, so it needs
        // laundering through nn() or the intrinsic null-check aborts the verify.
        verify(accountLockService).lock(
            eq(7L),
            nn(eq("Multi-accounting confirmed by Tribunal")),
            eq(1L),
            until.capture(),
            nn(eq(AccountLockKind.FREEZE)),
        )

        // A tolerance, never an exact Date: `now` is stamped inside resolve().
        val expected = Date(before.time + props.temporaryLockDays * 86_400_000)

        assertThat(until.value).isCloseTo(expected, 5000)
    }

    @Test
    fun aGuiltyChatAbuseVerdictPenalizesReputationButLeavesAccessAlone() {
        givenFourGuiltyVotesOn(TribunalCaseType.CHAT_ABUSE)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verify(reputationService).applyEvent(
            7L,
            -5,
            "Chat abuse confirmed by Tribunal",
            ReputationSource.TRIBUNAL,
            1L,
            null,
        )
        verifyNoInteractions(accountLockService)
    }

    /**
     * The other half of CHAT_ABUSE's published sentence: "−5 reputation · 7-day
     * chat mute". Until this existed the second clause was a promise the code
     * could not keep.
     */
    @Test
    fun aGuiltyChatAbuseVerdictMutesTheAccusedForSevenDays() {
        givenFourGuiltyVotesOn(TribunalCaseType.CHAT_ABUSE)

        val before = Date()

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        val until = ArgumentCaptor.forClass(Date::class.java)

        verify(chatMuteService).mute(
            eq(7L),
            nn(eq("Chat abuse confirmed by Tribunal")),
            eq(1L),
            until.capture(),
        )

        // A tolerance, never an exact Date: `now` is stamped inside resolve().
        assertThat(until.value).isCloseTo(Date(before.time + 7 * 86_400_000L), 5000)
    }

    @Test
    fun aGuiltyEngineAssistanceVerdictLocksButDoesNotMute() {
        // A mute is for what somebody said. Cheating is not something somebody
        // said, and it carries its own, harsher sanction.
        givenFourGuiltyVotesOn(TribunalCaseType.ENGINE_ASSISTANCE)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(chatMuteService)
    }

    @Test
    fun aNotGuiltyChatAbuseVerdictMutesNobody() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity(TribunalCaseType.CHAT_ABUSE)))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            listOf(
                sealed("m1", VoteChoice.NOT_GUILTY),
                sealed("m2", VoteChoice.NOT_GUILTY),
                sealed("m3", VoteChoice.NOT_GUILTY),
                sealed("m4", VoteChoice.NOT_GUILTY),
                sealed("m5", VoteChoice.NOT_GUILTY),
            ),
        )

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(chatMuteService)
    }

    /**
     * Pins an inherited gap rather than fixing it: when the accused nickname does
     * not resolve, the case still saves RESOLVED/GUILTY but gets no reputation
     * event, no verdict event — and now no lock.
     */
    @Test
    fun aGuiltyVerdictAgainstAnUnresolvableNicknameLocksNothing() {
        givenFourGuiltyVotesOn(TribunalCaseType.ENGINE_ASSISTANCE)
        given(userRepository.findByNickname("accused")).willReturn(null)

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(accountLockService)
    }

    @Test
    fun aNotGuiltyVerdictLocksNothing() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L))
            .willReturn((1..5).map { sealed("m$it", VoteChoice.NOT_GUILTY) })
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(accountLockService)
    }

    @Test
    fun aSplitPanelEscalatesAndLocksNothing() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            listOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.NOT_GUILTY),
                sealed("m5", VoteChoice.NOT_GUILTY),
            ),
        )

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        verifyNoInteractions(accountLockService)
    }

    private fun givenFourGuiltyVotesOn(
        type: TribunalCaseType,
        roundNumber: Int? = null,
    ) {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity(type, roundNumber)))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            listOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.GUILTY),
                sealed("m5", VoteChoice.NOT_GUILTY),
            ),
        )
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())
    }

    @Test
    fun splitVotesEscalateWithoutAPenalty() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            listOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.NOT_GUILTY),
                sealed("m5", VoteChoice.NOT_GUILTY),
            ),
        )

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CaseStatus.ESCALATED)
        verifyNoInteractions(reputationService)
    }

    @Test
    fun unanimousNotGuiltyResolvesWithoutAPenalty() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            (1..5).map { sealed("m$it", VoteChoice.NOT_GUILTY) },
        )
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())

        service.castVote("m5", 1L, VoteChoice.NOT_GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.verdict).isEqualTo(Verdict.NOT_GUILTY)
        verifyNoInteractions(reputationService)
    }

    @Test
    fun resolveWaitsUntilEveryReviewerHasSealed() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m5"))
            .willReturn(TribunalVote(caseId = 1L, reviewerNickname = "m5"))
        given(voteRepository.findAllByCaseId(1L)).willReturn(
            listOf(
                sealed("m1", VoteChoice.GUILTY),
                sealed("m2", VoteChoice.GUILTY),
                sealed("m3", VoteChoice.GUILTY),
                sealed("m4", VoteChoice.GUILTY),
                TribunalVote(caseId = 1L, reviewerNickname = "m5"), // still unsealed
            ),
        )

        service.castVote("m5", 1L, VoteChoice.GUILTY, validRationale)

        verify(caseRepository, never()).save(nn(any(TribunalCase::class.java)))
        verifyNoInteractions(reputationService)
    }

    @Test
    fun rationaleUnderTwentyCharactersIsRejected() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))

        assertThatThrownBy { service.castVote("m1", 1L, VoteChoice.GUILTY, "too short") }
            .isInstanceOf(ApiException::class.java)
        verify(voteRepository, never()).save(nn(any(TribunalVote::class.java)))
    }

    @Test
    fun aNonAssignedReviewerIsRejected() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "stranger")).willReturn(null)

        assertThatThrownBy { service.castVote("stranger", 1L, VoteChoice.GUILTY, validRationale) }
            .isInstanceOf(ApiException::class.java)
        verify(voteRepository, never()).save(nn(any(TribunalVote::class.java)))
    }

    @Test
    fun anAlreadySealedVoteIsRejected() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCaseEntity()))
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, "m1"))
            .willReturn(sealed("m1", VoteChoice.GUILTY))

        assertThatThrownBy { service.castVote("m1", 1L, VoteChoice.GUILTY, validRationale) }
            .isInstanceOf(ApiException::class.java)
        verify(voteRepository, never()).save(nn(any(TribunalVote::class.java)))
    }

    /**
     * The term is stamped at open, so changing the property never moves a hearing
     * already under way — and 72h is what the appeal screen promises in writing.
     */
    @Test
    fun openCaseStampsClosesAtSeventyTwoHoursOut() {
        given(moderatorService.moderatorNicknames()).willReturn(listOf("m1", "m2", "m3", "m4", "m5"))
        given(gameRepository.findOpponentNicknamesSince(nn(anyString()), nn(any(Date::class.java))))
            .willReturn(emptyList())
        given(caseRepository.save(nn(any(TribunalCase::class.java)))).willReturn(openCaseEntity())
        given(userRepository.findByNickname(nn(anyString()))).willReturn(accusedUser())

        val before = Date()

        service.openEngineAssistanceCase(gameId = "g1", roundNumber = 1, accusedNickname = "accused", evidence = "94% match", stake = null)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)

        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.closesAt).isCloseTo(Date(before.time + props.votingWindow.toMillis()), 5000)
        // The round the case is about, kept with it (EG-489).
        assertThat(saved.value.roundNumber).isEqualTo(1)
    }
}
