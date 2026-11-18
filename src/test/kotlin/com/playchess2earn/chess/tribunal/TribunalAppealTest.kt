package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.chat.ChatModerationService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundId
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.game.SettledGameParties
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.event.FairPlayVerdictOverturnedEvent
import com.playchess2earn.chess.shared.event.TribunalAppealDecidedEvent
import com.playchess2earn.chess.shared.event.TribunalVerdictEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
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
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.Duration
import java.util.Date
import java.util.Optional

/**
 * Appeals: filing one, drawing a panel that owes nothing to the first, and
 * deciding it without punishing anybody a second time.
 *
 * Its own file rather than more of [TribunalServiceTest], which is already the
 * largest test in the module and is about the ordinary first hearing.
 */
class TribunalAppealTest {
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
    private val props = TribunalProperties() // window 72h, panel 5, threshold 4, statement 40, appeal window 14d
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

    private val statement =
        "Games 4087 and 4072 followed my King's Gambit preparation move for move, and I can show the study."

    private val validRationale = "Read the statement and re-ran the analysis with it in mind."

    private fun convictedCase(
        type: TribunalCaseType = TribunalCaseType.ENGINE_ASSISTANCE,
        resolvedAt: Date = Date(),
    ) = TribunalCase(
        id = 1L,
        gameId = "g1",
        roundNumber = 3,
        type = type,
        accusedNickname = "accused",
        evidence = "Average engine match 96% across 4 recent rated games",
        status = CaseStatus.RESOLVED,
        verdict = Verdict.GUILTY,
        penaltySummary = type.penaltySummary,
        resolvedAt = resolvedAt,
    )

    private fun appealCase(id: Long = 2L) =
        TribunalCase(
            id = id,
            gameId = "g1",
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            accusedNickname = "accused",
            status = CaseStatus.OPEN,
            appealOfCaseId = 1L,
            statement = statement,
        )

    private fun sealed(
        caseId: Long,
        nickname: String,
        choice: VoteChoice,
    ) = TribunalVote(caseId = caseId, reviewerNickname = nickname, vote = choice, sealedAt = Date())

    private fun accusedUser() = User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    /** The original panel, as assigned rows — sealed or not. */
    private fun originalPanel() =
        listOf(
            sealed(1L, "m1", VoteChoice.GUILTY),
            sealed(1L, "m2", VoteChoice.GUILTY),
            sealed(1L, "m3", VoteChoice.GUILTY),
            sealed(1L, "m4", VoteChoice.GUILTY),
            // Assigned and never voted. Still barred from the appeal: they read the case.
            TribunalVote(caseId = 1L, reviewerNickname = "m5"),
        )

    private fun givenAppealable(case: TribunalCase = convictedCase()) {
        given(caseRepository.findById(1L)).willReturn(Optional.of(case))
        given(caseRepository.existsByAppealOfCaseId(1L)).willReturn(false)
        given(voteRepository.findAllByCaseId(1L)).willReturn(originalPanel())
        given(gameRepository.findOpponentNicknamesSince(nn(anyString()), nn(any(Date::class.java))))
            .willReturn(emptyList())
        given(caseRepository.save(nn(any(TribunalCase::class.java)))).willReturn(appealCase())
        given(userRepository.findByNickname(nn(anyString()))).willReturn(accusedUser())
    }

    private fun status(thrown: Throwable) = (thrown as ResponseStatusException).statusCode

    // ---------------------------------------------------------------- filing

    @Test
    fun onlyTheAccusedMayAppeal() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(convictedCase()))

        assertThatThrownBy { service.openAppeal(1L, "someone_else", statement) }
            .isInstanceOf(ApiException::class.java)
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.FORBIDDEN) })

        verify(caseRepository, never()).save(nn(any(TribunalCase::class.java)))
    }

    /**
     * The 403 lands before any state check, so a stranger cannot map out a case
     * by reading which refusal comes back.
     */
    @Test
    fun aStrangerLearnsNothingAboutTheCaseFromTheRefusal() {
        given(caseRepository.findById(1L))
            .willReturn(Optional.of(convictedCase().copy(status = CaseStatus.OPEN, verdict = null)))

        assertThatThrownBy { service.openAppeal(1L, "someone_else", statement) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.FORBIDDEN) })

        verify(caseRepository, never()).existsByAppealOfCaseId(1L)
    }

    @Test
    fun anAppealOnANotGuiltyCaseIsRejected() {
        given(caseRepository.findById(1L))
            .willReturn(Optional.of(convictedCase().copy(verdict = Verdict.NOT_GUILTY)))

        assertThatThrownBy { service.openAppeal(1L, "accused", statement) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
    }

    @Test
    fun anAppealOnAnUnresolvedCaseIsRejected() {
        given(caseRepository.findById(1L))
            .willReturn(Optional.of(convictedCase().copy(status = CaseStatus.OPEN, verdict = null)))

        assertThatThrownBy { service.openAppeal(1L, "accused", statement) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
    }

    @Test
    fun aSecondAppealOnTheSameCaseIsRejected() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(convictedCase()))
        given(caseRepository.existsByAppealOfCaseId(1L)).willReturn(true)

        assertThatThrownBy { service.openAppeal(1L, "accused", statement) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
    }

    @Test
    fun anAppealPastTheWindowIsRejected() {
        val longAgo = Date(System.currentTimeMillis() - Duration.ofDays(30).toMillis())

        given(caseRepository.findById(1L)).willReturn(Optional.of(convictedCase(resolvedAt = longAgo)))
        given(caseRepository.existsByAppealOfCaseId(1L)).willReturn(false)

        assertThatThrownBy { service.openAppeal(1L, "accused", statement) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
    }

    @Test
    fun anAppealOfAnAppealIsRejected() {
        given(caseRepository.findById(2L))
            .willReturn(Optional.of(appealCase().copy(status = CaseStatus.RESOLVED, verdict = Verdict.GUILTY)))

        assertThatThrownBy { service.openAppeal(2L, "accused", statement) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
    }

    @Test
    fun aStatementUnderTheMinimumIsRejected() {
        givenAppealable()

        assertThatThrownBy { service.openAppeal(1L, "accused", "wasn't me") }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.BAD_REQUEST) })

        verify(caseRepository, never()).save(nn(any(TribunalCase::class.java)))
    }

    @Test
    fun theAppealPanelExcludesEveryReviewerAssignedToTheOriginalCase() {
        givenAppealable()
        given(moderatorService.moderatorNicknames())
            .willReturn(listOf("accused", "m1", "m2", "m3", "m4", "m5", "n1", "n2", "n3", "n4", "n5"))

        service.openAppeal(1L, "accused", statement)

        val votes = ArgumentCaptor.forClass(TribunalVote::class.java)
        verify(voteRepository, times(5)).save(nn(votes.capture()))
        assertThat(votes.allValues.map { it.reviewerNickname })
            .`as`("m5 was assigned to the original case and never voted — still barred")
            .doesNotContain("accused", "m1", "m2", "m3", "m4", "m5")
            .containsExactlyInAnyOrder("n1", "n2", "n3", "n4", "n5")
    }

    @Test
    fun theFiledAppealCarriesTheStatementAndPointsAtTheOriginal() {
        givenAppealable()
        given(moderatorService.moderatorNicknames()).willReturn(listOf("n1", "n2", "n3", "n4", "n5"))

        service.openAppeal(1L, "accused", "   $statement   ")

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.appealOfCaseId).isEqualTo(1L)
        assertThat(saved.value.statement).isEqualTo(statement)
        assertThat(saved.value.status).isEqualTo(CaseStatus.OPEN)
        assertThat(saved.value.type).isEqualTo(TribunalCaseType.ENGINE_ASSISTANCE)
    }

    @Test
    fun anAppealIsAboutTheRoundOfTheCaseItAppeals() {
        givenAppealable()
        given(moderatorService.moderatorNicknames()).willReturn(listOf("n1", "n2", "n3", "n4", "n5"))

        service.openAppeal(1L, "accused", statement)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.gameId).isEqualTo("g1")
        assertThat(saved.value.roundNumber).isEqualTo(3)
    }

    /**
     * A panel too small to reach the threshold could never overturn anything, so
     * seating one would silently spend the single appeal this case gets.
     */
    @Test
    fun anAppealIsRefusedWhenFewerThanThresholdIndependentReviewersExist() {
        givenAppealable()
        given(moderatorService.moderatorNicknames())
            .willReturn(listOf("m1", "m2", "m3", "m4", "m5", "n1", "n2", "n3"))

        assertThatThrownBy { service.openAppeal(1L, "accused", statement) }
            .isInstanceOf(CodedApiException::class.java)
            .satisfies({
                assertThat(status(it)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                assertThat((it as CodedApiException).code).isEqualTo(ApiErrorCode.APPEAL_NO_REVIEWERS)
            })
    }

    @Test
    fun aRefusedAppealWritesNoCase() {
        givenAppealable()
        given(moderatorService.moderatorNicknames()).willReturn(listOf("m1", "m2", "m3", "n1"))

        assertThatThrownBy { service.openAppeal(1L, "accused", statement) }

        verify(caseRepository, never()).save(nn(any(TribunalCase::class.java)))
        verify(voteRepository, never()).save(nn(any(TribunalVote::class.java)))
    }

    // -------------------------------------------------------------- deciding

    private fun givenAppealVotes(vararg choices: VoteChoice) {
        given(caseRepository.findById(2L)).willReturn(Optional.of(appealCase()))
        given(caseRepository.findById(1L)).willReturn(Optional.of(convictedCase()))
        given(voteRepository.findByCaseIdAndReviewerNickname(2L, "n5"))
            .willReturn(TribunalVote(caseId = 2L, reviewerNickname = "n5"))
        given(voteRepository.findAllByCaseId(2L)).willReturn(
            choices.mapIndexed { i, choice -> sealed(2L, "n${i + 1}", choice) },
        )
        given(userRepository.findByNickname("accused")).willReturn(accusedUser())
    }

    private fun fourNotGuilty() =
        givenAppealVotes(
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.GUILTY,
        )

    @Test
    fun fourNotGuiltyVotesOverturnAndLiftTheLock() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository, times(2)).save(nn(saved.capture()))

        val appeal = saved.allValues.first { it.appealOfCaseId != null }
        assertThat(appeal.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(appeal.verdict).isEqualTo(Verdict.NOT_GUILTY)
        assertThat(appeal.penaltySummary).isEqualTo("Original verdict overturned")

        verify(accountLockService).lift(nn(org.mockito.ArgumentMatchers.eq(1L)), nn(anyString()))
    }

    @Test
    fun anOverturnReversesTheReputationPenaltyExactly() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        // ENGINE_ASSISTANCE is -40, so the reversal is +40, attributed to the
        // platform (SYSTEM) rather than to a panel, and tied to the APPEAL.
        verify(reputationService).applyEvent(
            7L,
            40,
            "Tribunal verdict overturned on appeal",
            ReputationSource.SYSTEM,
            2L,
            null,
        )
    }

    @Test
    fun anOverturnUnhidesTheMessagesTheOriginalCaseHid() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        verify(chatModerationService).unhideMessages(1L)
        verify(chatMuteService).lift(nn(org.mockito.ArgumentMatchers.eq(1L)), nn(anyString()))
    }

    @Test
    fun anOverturnStampsOverturnedAtOnTheOriginalCase() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository, times(2)).save(nn(saved.capture()))

        val original = saved.allValues.first { it.appealOfCaseId == null }
        assertThat(original.id).isEqualTo(1L)
        assertThat(original.overturnedAt).isNotNull()
        assertThat(original.overturnedByCaseId).isEqualTo(2L)
        // Written once at open, and every copy keeps it (EG-489).
        assertThat(original.roundNumber).isEqualTo(3)
    }

    /** EG-445: overturned on appeal, the round the cheat "won" counts again. */
    @Test
    fun anOverturnPutsTheRoundItTookOutBack() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        verify(roundAnnulmentService).restoreAnnulledBy(1L)
    }

    /**
     * Two guilty verdicts on one round: the first one's mark came off with its
     * overturn, and the one still standing puts its own back.
     */
    @Test
    fun anOverturnLeavesOutARoundAnotherStandingVerdictTookOut() {
        fourNotGuilty()
        given(roundAnnulmentService.restoreAnnulledBy(1L)).willReturn(listOf(GameRoundId("g1", 3)))
        given(caseRepository.findStandingVerdictsOnRound("g1", 3)).willReturn(
            listOf(
                TribunalCase(
                    id = 5L,
                    gameId = "g1",
                    roundNumber = 3,
                    type = TribunalCaseType.ENGINE_ASSISTANCE,
                    accusedNickname = "accused",
                    status = CaseStatus.RESOLVED,
                    verdict = Verdict.GUILTY,
                ),
            ),
        )

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        verify(roundAnnulmentService).annulWonBy(5L, "g1", 3, "accused")
    }

    @Test
    fun anAppealThatFallsShortLeavesTheVerdictStanding() {
        givenAppealVotes(
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
        )

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.verdict).isEqualTo(Verdict.GUILTY)
        assertThat(saved.value.penaltySummary).isEqualTo("Original verdict stands")

        verify(accountLockService, never()).lift(nn(org.mockito.ArgumentMatchers.anyLong()), nn(anyString()))
        verify(roundAnnulmentService, never()).restoreAnnulledBy(org.mockito.ArgumentMatchers.anyLong())
    }

    /**
     * The load-bearing invariant of the whole feature: losing an appeal must not
     * cost a second conviction.
     */
    @Test
    fun anAppealNeverAppliesAPenaltyOfItsOwn() {
        givenAppealVotes(
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
        )

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        verify(reputationService, never()).applyEvent(
            nn(org.mockito.ArgumentMatchers.anyLong()),
            org.mockito.ArgumentMatchers.anyInt(),
            nn(anyString()),
            nn(any(ReputationSource::class.java)),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(),
        )
        verify(accountLockService, never()).lock(
            nn(org.mockito.ArgumentMatchers.anyLong()),
            nn(anyString()),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.any(Date::class.java),
            nn(org.mockito.ArgumentMatchers.any(AccountLockKind::class.java)),
        )
        verify(chatMuteService, never()).mute(
            nn(org.mockito.ArgumentMatchers.anyLong()),
            nn(anyString()),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.any(Date::class.java),
        )
        verify(chatModerationService, never()).hideReportedMessages(org.mockito.ArgumentMatchers.anyLong())
    }

    /**
     * A split panel on an ordinary case escalates. On an appeal there is nowhere
     * to escalate to, and "we could not agree" is the same answer to the
     * appellant as "the verdict stands".
     */
    @Test
    fun anAppealNeverEscalates() {
        givenAppealVotes(
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.ABSTAIN,
        )

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val saved = ArgumentCaptor.forClass(TribunalCase::class.java)
        verify(caseRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(CaseStatus.RESOLVED)
        assertThat(saved.value.verdict).isEqualTo(Verdict.GUILTY)
    }

    @Test
    fun anAppealPublishesTheAppealEventAndNotTheVerdictEvent() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val event = ArgumentCaptor.forClass(TribunalAppealDecidedEvent::class.java)
        verify(eventPublisher).publishEvent(nn(event.capture()))
        assertThat(event.value.appealCaseId).isEqualTo(2L)
        assertThat(event.value.originalCaseId).isEqualTo(1L)
        assertThat(event.value.accusedUserId).isEqualTo(7L)
        assertThat(event.value.overturned).isTrue()

        verify(eventPublisher, never()).publishEvent(nn(any(TribunalVerdictEvent::class.java)))
    }

    // ------------------------------------- the clawback comes back (EG-571)

    /** What case 1's verdict paid [victim]: 10.50, 9.50 of it clawed back off the accused. */
    private fun paidRefund(victim: User) =
        FairPlayRefund(
            id = 40L,
            caseId = 1L,
            gameId = "g1",
            roundNumber = 3,
            victim = victim,
            offenderUserId = 7L,
            stakeAmount = BigDecimal("10.00"),
            feeAmount = BigDecimal("0.50"),
            refundedAmount = BigDecimal("10.50"),
            clawedBackAmount = BigDecimal("9.50"),
            platformCoveredAmount = BigDecimal("1.00"),
            paidAt = Date(),
        )

    private fun player(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    /** Round 3 of g1, as the case names it: [white] beat [black]. */
    private fun roundThree(
        white: String,
        black: String,
    ) {
        given(gameRepository.findSettledRound("g1", 3, GameStatus.FINISHED)).willReturn(
            SettledGameParties(
                gameId = "g1",
                whiteNickname = white,
                blackNickname = black,
                winnerSide = GameSide.WHITE,
                stakeAmount = BigDecimal("10.00"),
                rakeAmount = BigDecimal("0.50"),
                settled = true,
                roundNumber = 3,
            ),
        )
    }

    private fun overturnedEvents(): List<FairPlayVerdictOverturnedEvent> {
        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(nn(events.capture()))

        return events.allValues.filterIsInstance<FairPlayVerdictOverturnedEvent>()
    }

    @Test
    fun anOverturnReturnsTheClawbackOfTheCaseItOverturnsOnce() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        verify(fairPlayRefundService, times(1)).returnClawback(org.mockito.ArgumentMatchers.eq(1L), nn(any(Date::class.java)))
    }

    @Test
    fun anAppealThatFallsShortReturnsNothing() {
        givenAppealVotes(
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.NOT_GUILTY,
            VoteChoice.GUILTY,
            VoteChoice.GUILTY,
        )

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        verify(fairPlayRefundService, never()).returnClawback(anyLong(), nn(any(Date::class.java)))
        assertThat(overturnedEvents()).isEmpty()
    }

    @Test
    fun anOverturnTellsTheVictimItRefundedThatTheRefundStaysTheirs() {
        fourNotGuilty()
        given(fairPlayRefundService.returnClawback(org.mockito.ArgumentMatchers.eq(1L), nn(any(Date::class.java))))
            .willReturn(paidRefund(player(9L, "victim")))

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val event = overturnedEvents().single()

        assertThat(event.caseId).isEqualTo(1L)
        assertThat(event.opponentUserId).isEqualTo(9L)
        assertThat(event.refundUsd).isEqualByComparingTo("10.50")
    }

    /** A round that refunded nobody — casual, or never settled — still had somebody on the other side of it. */
    @Test
    fun anOverturnThatRefundedNobodyTellsTheOtherPlayerOnTheCaseRound() {
        fourNotGuilty()
        roundThree(white = "opponent", black = "accused")
        given(userRepository.findByNickname("opponent")).willReturn(player(11L, "opponent"))

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        val event = overturnedEvents().single()

        assertThat(event.caseId).isEqualTo(1L)
        assertThat(event.opponentUserId).isEqualTo(11L)
        assertThat(event.refundUsd).isNull()
    }

    @Test
    fun anOverturnWithNobodyOnTheOtherSideTellsNobody() {
        fourNotGuilty()

        service.castVote("n5", 2L, VoteChoice.GUILTY, validRationale)

        assertThat(overturnedEvents()).isEmpty()
    }
}
