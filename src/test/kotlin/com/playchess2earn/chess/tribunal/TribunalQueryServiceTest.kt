package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.FairPlayQueryService
import com.playchess2earn.chess.game.CaseRoundRow
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.EarningsQueryService
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.tribunal.dto.AppealBlockReason
import com.playchess2earn.chess.tribunal.dto.ModeratorBondDto
import com.playchess2earn.chess.tribunal.dto.TribunalCaseGameDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import java.math.BigDecimal
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.isNull
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.util.Date
import java.util.Optional

class TribunalQueryServiceTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val fairPlayQueryService = mock(FairPlayQueryService::class.java)

    private val props = TribunalProperties()
    private val appealPolicy = TribunalAppealPolicy(caseRepository, props)

    private val moderatorBondService = mock(ModeratorBondService::class.java)
    private val calibrationService = mock(CalibrationService::class.java)
    private val refundRepository = mock(FairPlayRefundRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val earningsQueryService = mock(EarningsQueryService::class.java)

    private val service =
        TribunalQueryService(
            caseRepository,
            voteRepository,
            moderatorService,
            userRepository,
            fairPlayQueryService,
            appealPolicy,
            moderatorBondService,
            calibrationService,
            props,
            refundRepository,
            gameRepository,
            earningsQueryService,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** The bond as a sitting moderator holds it; the status DTO is never built without one. */
    private fun heldBond() =
        ModeratorBondDto(
            requiredUsd = BigDecimal("20.00"),
            heldUsd = BigDecimal("20.00"),
            state = ModeratorBondState.HELD,
            postedAt = 1_700_000_000_000,
            settledAt = null,
            returnAccuracyPct = 70,
        )

    /** Every axis met, the test and the bond done — the moderator's own snapshot. */
    private fun eligible() =
        EligibilitySnapshot(
            reputationHave = 95,
            reputationNeed = 90,
            gamesHave = 4101,
            gamesNeed = 500,
            accountAgeMonthsHave = 60,
            accountAgeMonthsNeed = 6,
            calibrationPassed = true,
            calibrationScore = 7,
            calibrationPassMark = 6,
            calibrationQuestions = 8,
            bondHeldUsd = BigDecimal("20.00"),
            bondRequiredUsd = BigDecimal("20.00"),
        )

    private fun openCase() =
        TribunalCase(
            id = 1L,
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            accusedNickname = "kingslayer_x",
            evidence = "94% engine match",
            status = CaseStatus.OPEN,
            closesAt = Date(1_700_000_000_000),
        )

    private fun vote(
        nickname: String,
        choice: VoteChoice?,
        sealed: Boolean,
    ) = TribunalVote(
        caseId = 1L,
        reviewerNickname = nickname,
        vote = choice,
        rationale = if (sealed) "a sufficiently long written rationale" else null,
        sealedAt = if (sealed) Date() else null,
    )

    @Test
    fun openCasesMaskTheAccusedAndExposeOnlySealedCounts() {
        given(caseRepository.findAllByStatusOrderByClosesAtAsc(CaseStatus.OPEN)).willReturn(listOf(openCase()))
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(
            listOf(
                vote("m1", VoteChoice.GUILTY, sealed = true),
                vote("m2", VoteChoice.NOT_GUILTY, sealed = true),
                vote("m3", null, sealed = false),
                vote("m4", null, sealed = false),
                vote("m5", null, sealed = false),
            ),
        )

        val dto = service.openCases(viewerNickname = null).single()

        assertThat(dto.accusedMasked).isEqualTo("k*****_x")
        assertThat(dto.votesIn).isEqualTo(2)
        assertThat(dto.votesNeeded).isEqualTo(5)
        assertThat(dto.canReview).isFalse()
        assertThat(dto.hasVoted).isFalse()
    }

    @Test
    fun canReviewOnlyForAnAssignedUnsealedViewer() {
        given(caseRepository.findAllByStatusOrderByClosesAtAsc(CaseStatus.OPEN)).willReturn(listOf(openCase()))
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(
            listOf(
                vote("sealedMod", VoteChoice.GUILTY, sealed = true),
                vote("freshMod", null, sealed = false),
            ),
        )

        assertThat(service.openCases("freshMod").single().canReview).isTrue()
        assertThat(service.openCases("freshMod").single().hasVoted).isFalse()
        assertThat(service.openCases("sealedMod").single().canReview).isFalse()
        assertThat(service.openCases("sealedMod").single().hasVoted).isTrue()
        assertThat(service.openCases("stranger").single().canReview).isFalse()
    }

    // ------------------------------------------ an appeal's statement (EG-572)

    private val filedStatement = "The preparation file predates the game by a month, and I can show it."

    /** An open appeal of case 1500, its panel two: one sealed, one yet to vote. */
    private fun givenAnOpenAppeal() {
        given(caseRepository.findAllByStatusOrderByClosesAtAsc(CaseStatus.OPEN))
            .willReturn(
                listOf(
                    TribunalCase(
                        id = 1L,
                        type = TribunalCaseType.ENGINE_ASSISTANCE,
                        accusedNickname = "kingslayer_x",
                        status = CaseStatus.OPEN,
                        closesAt = Date(1_700_000_000_000),
                        appealOfCaseId = 1500L,
                        statement = filedStatement,
                    ),
                ),
            )
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(
            listOf(
                vote("sealedMod", VoteChoice.NOT_GUILTY, sealed = true),
                vote("freshMod", null, sealed = false),
            ),
        )
    }

    /**
     * `GET /tribunal/cases` is public, and an appellant's statement is their
     * own account of a live case against them: it goes to the reviewers
     * hearing it, and to nobody else.
     */
    @Test
    fun `an open appeal's statement reaches the panel hearing it and nobody else`() {
        givenAnOpenAppeal()

        assertThat(service.openCases(null).single().statement).`as`("anonymous").isNull()
        assertThat(service.openCases("stranger").single().statement)
            .`as`("another player, or a moderator off this panel")
            .isNull()
        assertThat(service.openCases("freshMod").single().statement).`as`("on the panel, yet to vote").isEqualTo(filedStatement)
        assertThat(service.openCases("sealedMod").single().statement).`as`("on the panel, voted").isEqualTo(filedStatement)
    }

    @Test
    fun `everyone still sees that an open case is an appeal`() {
        givenAnOpenAppeal()

        assertThat(service.openCases(null).single().appealOfCaseId).isEqualTo(1500L)
    }

    @Test
    fun archiveRevealsTheAccusedAndTheFullPanel() {
        val resolved =
            TribunalCase(
                id = 2L,
                type = TribunalCaseType.CHAT_ABUSE,
                accusedNickname = "vasilisa_andrevna",
                status = CaseStatus.RESOLVED,
                verdict = Verdict.GUILTY,
                penaltySummary = "−5 reputation · 7-day chat mute",
                resolvedAt = Date(1_700_000_000_000),
            )
        givenArchive(listOf(resolved))
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(
            listOf(
                TribunalVote(caseId = 2L, reviewerNickname = "m1", vote = VoteChoice.GUILTY, rationale = "clear", sealedAt = Date()),
                TribunalVote(caseId = 2L, reviewerNickname = "m2", vote = VoteChoice.NOT_GUILTY, rationale = "unsure", sealedAt = Date()),
            ),
        )
        given(moderatorService.accuracyPct(nn(anyString()))).willReturn(90)

        val dto = service.archive().items.single()

        assertThat(dto.accused).isEqualTo("vasilisa_andrevna") // revealed
        assertThat(dto.verdict).isEqualTo(Verdict.GUILTY)
        assertThat(dto.panel).hasSize(2)
        assertThat(dto.panel.map { it.rationale }).containsExactly("clear", "unsure")
        assertThat(dto.agree).isEqualTo(1) // one GUILTY vote matches the GUILTY verdict
        assertThat(dto.total).isEqualTo(2)
    }

    private fun resolvedCase() =
        TribunalCase(
            id = 1531L,
            gameId = null, // auto-detected engine cases link no game
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            accusedNickname = "winged004",
            evidence = "Average engine match 96% across 4 recent rated games",
            status = CaseStatus.RESOLVED,
            verdict = Verdict.GUILTY,
            penaltySummary = "−40 reputation · winnings from the flagged games returned",
            resolvedAt = Date(1_700_000_000_000),
        )

    @Test
    fun archivedCaseReturnsTheAssembledCaseWithItsEvidenceAndPanel() {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(resolvedCase()))
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(
            listOf(
                TribunalVote(
                    caseId = 1531L,
                    reviewerNickname = "kingslayer_x",
                    vote = VoteChoice.GUILTY,
                    rationale = "engine match stays above 95%",
                    sealedAt = Date(),
                ),
                TribunalVote(
                    caseId = 1531L,
                    reviewerNickname = "queens_gambit_irl",
                    vote = VoteChoice.NOT_GUILTY,
                    rationale = "three games is a thin sample",
                    sealedAt = Date(),
                ),
            ),
        )
        given(moderatorService.accuracyPct(nn(anyString()))).willReturn(97)

        val dto = service.archivedCase(1531L)

        assertThat(dto.id).isEqualTo(1531L)
        assertThat(dto.verdict).isEqualTo(Verdict.GUILTY)
        // The evidence is the only truthful source for the lockout's match figure.
        assertThat(dto.evidence).isEqualTo("Average engine match 96% across 4 recent rated games")
        assertThat(dto.gameId).isNull()
        assertThat(dto.panel).hasSize(2)
        assertThat(dto.agree).isEqualTo(1)
        assertThat(dto.total).isEqualTo(2)
    }

    @Test
    fun archivedCaseIs404ForAnUnknownId() {
        given(caseRepository.findById(404L)).willReturn(Optional.empty())

        assertThatThrownBy { service.archivedCase(404L) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No case with id 404")
    }

    /** The archive is resolved cases only — an open case must not leak through it. */
    @Test
    fun archivedCaseIs404ForACaseThatIsNotResolved() {
        given(caseRepository.findById(1L)).willReturn(Optional.of(openCase()))

        assertThatThrownBy { service.archivedCase(1L) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("is not resolved")
    }

    @Test
    fun moderatorStatusReflectsTheRoleAndEligibility() {
        val user =
            User(
                id = 9L,
                email = "m@example.com",
                nickname = "mod",
                roles = listOf(UserRole.USER, UserRole.MODERATOR),
                reputation = 95,
            )
        given(userRepository.findById(9L)).willReturn(Optional.of(user))
        given(moderatorService.eligibility(9L)).willReturn(
            EligibilitySnapshot(
                reputationHave = 95,
                reputationNeed = 90,
                gamesHave = 4101,
                gamesNeed = 500,
                accountAgeMonthsHave = 60,
                accountAgeMonthsNeed = 6,
                calibrationPassed = true,
                calibrationScore = 7,
                calibrationPassMark = 6,
                calibrationQuestions = 8,
                bondHeldUsd = BigDecimal("20.00"),
                bondRequiredUsd = BigDecimal("20.00"),
            ),
        )
        given(moderatorService.accuracyPct("mod")).willReturn(94)
        given(moderatorService.reviewedCount("mod")).willReturn(117)
        given(moderatorBondService.state(9L)).willReturn(
            ModeratorBondDto(
                requiredUsd = BigDecimal("20.00"),
                heldUsd = BigDecimal("20.00"),
                state = ModeratorBondState.HELD,
                postedAt = 1_700_000_000_000,
                settledAt = null,
                returnAccuracyPct = 70,
            ),
        )

        val dto = service.moderatorStatus(9L)

        assertThat(dto.isModerator).isTrue()
        assertThat(dto.accuracyPct).isEqualTo(94)
        assertThat(dto.reviewedCount).isEqualTo(117)
        assertThat(dto.eligibility.meetsAll).isTrue()
        assertThat(dto.eligibility.gamesHave).isEqualTo(4101)
        assertThat(dto.bond.heldUsd).isEqualByComparingTo("20.00")
    }

    @Test
    fun `a moderator reads what the fine pool paid them this month`() {
        val user =
            User(
                id = 9L,
                email = "m@example.com",
                nickname = "mod",
                roles = listOf(UserRole.USER, UserRole.MODERATOR),
                reputation = 95,
            )
        given(userRepository.findById(9L)).willReturn(Optional.of(user))
        given(moderatorService.eligibility(9L)).willReturn(eligible())
        given(moderatorService.accuracyPct("mod")).willReturn(94)
        given(moderatorService.reviewedCount("mod")).willReturn(117)
        given(moderatorBondService.state(9L)).willReturn(heldBond())
        given(earningsQueryService.moderatorFeesThisMonth(9L)).willReturn(BigDecimal("18.50"))

        val dto = service.moderatorStatus(9L)

        // The figure the mockup prints beside the accuracy, and the one the
        // screen has promised candidates in writing all along.
        assertThat(dto.earningsThisMonthUsd).isEqualByComparingTo("18.50")
    }

    @Test
    fun `a candidate who is not a moderator is told nothing about moderator earnings`() {
        val user =
            User(
                id = 9L,
                email = "c@example.com",
                nickname = "candidate",
                roles = listOf(UserRole.USER),
                reputation = 95,
            )
        given(userRepository.findById(9L)).willReturn(Optional.of(user))
        given(moderatorService.eligibility(9L)).willReturn(eligible())
        given(moderatorBondService.state(9L)).willReturn(heldBond())

        val dto = service.moderatorStatus(9L)

        // Null, not zero, exactly as accuracy and the reviewed count are: the
        // card for a candidate has no earnings line at all, and a $0.00 on it
        // would read as a moderator who earned nothing.
        assertThat(dto.earningsThisMonthUsd).isNull()
        verify(earningsQueryService, never()).moderatorFeesThisMonth(anyLong())
    }

    @Test
    fun `a candidate who has earned the three axes but done neither step is baseline-only`() {
        val user =
            User(
                id = 9L,
                email = "c@example.com",
                nickname = "cand",
                roles = listOf(UserRole.USER),
                reputation = 95,
            )

        given(userRepository.findById(9L)).willReturn(Optional.of(user))
        given(moderatorService.eligibility(9L)).willReturn(
            EligibilitySnapshot(
                reputationHave = 95,
                reputationNeed = 90,
                gamesHave = 4101,
                gamesNeed = 500,
                accountAgeMonthsHave = 60,
                accountAgeMonthsNeed = 6,
                calibrationPassMark = 6,
                calibrationQuestions = 8,
                bondRequiredUsd = BigDecimal("20.00"),
            ),
        )
        given(moderatorBondService.state(9L)).willReturn(
            ModeratorBondDto(
                requiredUsd = BigDecimal("20.00"),
                heldUsd = BigDecimal.ZERO,
                state = null,
                postedAt = null,
                settledAt = null,
                returnAccuracyPct = 70,
            ),
        )

        val dto = service.moderatorStatus(9L)

        // Both ship: the client enables the button on the baseline and reads
        // meetsAll to know whether the last two steps are done.
        assertThat(dto.eligibility.meetsBaseline).isTrue()
        assertThat(dto.eligibility.meetsAll).isFalse()
        assertThat(dto.bond.heldUsd).isEqualByComparingTo("0")
    }

    // --------------------------------------------------------- appeal state

    private fun convicted() =
        TribunalCase(
            id = 1531L,
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            accusedNickname = "winged004",
            status = CaseStatus.RESOLVED,
            verdict = Verdict.GUILTY,
            resolvedAt = Date(),
        )

    @Test
    fun `the appeal state is refused to anyone but the accused`() {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(convicted()))

        assertThatThrownBy { service.appealState(1531L, "a_stranger") }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `a convicted case inside the window can be appealed`() {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(convicted()))
        given(caseRepository.existsByAppealOfCaseId(1531L)).willReturn(false)
        given(caseRepository.findByAppealOfCaseId(1531L)).willReturn(null)

        val state = service.appealState(1531L, "winged004")

        assertThat(state.canAppeal).isTrue()
        assertThat(state.blockedBy).isNull()
        assertThat(state.appealDeadline).isNotNull()
        assertThat(state.minStatementChars).isEqualTo(props.minStatementChars)
        assertThat(state.appealCaseId).isNull()
    }

    @Test
    fun `a case that has already been appealed says so`() {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(convicted()))
        given(caseRepository.existsByAppealOfCaseId(1531L)).willReturn(true)
        given(caseRepository.findByAppealOfCaseId(1531L)).willReturn(null)

        val state = service.appealState(1531L, "winged004")

        assertThat(state.canAppeal).isFalse()
        assertThat(state.blockedBy).isEqualTo(AppealBlockReason.ALREADY_APPEALED)
    }

    /** Blind while it is open: counts, never who voted or how. */
    @Test
    fun `the appeal state reports blind vote counts only`() {
        val appeal =
            TribunalCase(
                id = 1600L,
                type = TribunalCaseType.ENGINE_ASSISTANCE,
                accusedNickname = "winged004",
                status = CaseStatus.OPEN,
                appealOfCaseId = 1531L,
                statement = "the study file predates the games",
                openedAt = Date(),
                closesAt = Date(),
            )

        given(caseRepository.findById(1531L)).willReturn(Optional.of(convicted()))
        given(caseRepository.existsByAppealOfCaseId(1531L)).willReturn(true)
        given(caseRepository.findByAppealOfCaseId(1531L)).willReturn(appeal)
        given(voteRepository.findAllByCaseId(1600L)).willReturn(
            listOf(
                TribunalVote(caseId = 1600L, reviewerNickname = "n1", vote = VoteChoice.NOT_GUILTY, sealedAt = Date()),
                TribunalVote(caseId = 1600L, reviewerNickname = "n2", vote = VoteChoice.GUILTY, sealedAt = Date()),
                TribunalVote(caseId = 1600L, reviewerNickname = "n3"),
                TribunalVote(caseId = 1600L, reviewerNickname = "n4"),
                TribunalVote(caseId = 1600L, reviewerNickname = "n5"),
            ),
        )

        val state = service.appealState(1531L, "winged004")

        assertThat(state.appealCaseId).isEqualTo(1600L)
        assertThat(state.appealStatus).isEqualTo(CaseStatus.OPEN)
        assertThat(state.appealVotesIn).isEqualTo(2)
        assertThat(state.appealVotesNeeded).isEqualTo(5)
        assertThat(state.appealOutcome).isNull()
    }

    @Test
    fun `an overturned case says so in the archive`() {
        val overturned =
            convicted().copy(overturnedAt = Date(1_700_000_000_000), overturnedByCaseId = 1600L)

        given(caseRepository.findById(1531L)).willReturn(Optional.of(overturned))
        given(voteRepository.findAllByCaseIdIn(listOf(1531L))).willReturn(emptyList())

        val dto = service.archivedCase(1531L)

        assertThat(dto.overturnedAt).isEqualTo(1_700_000_000_000)
        assertThat(dto.overturnedByCaseId).isEqualTo(1600L)
    }

    /**
     * `total` counts reviewers who actually sealed a vote, so a timed-out case can
     * honestly read "2 of 2". Without the flag beside it, nothing distinguishes
     * that from a full hearing by a panel of two.
     */
    @Test
    fun `a timed-out case says so in the archive`() {
        given(caseRepository.findById(1531L))
            .willReturn(Optional.of(convicted().copy(timedOut = true)))
        given(voteRepository.findAllByCaseIdIn(listOf(1531L))).willReturn(emptyList())

        assertThat(service.archivedCase(1531L).timedOut).isTrue()
    }

    /**
     * The whole point of this endpoint: winning an appeal lifts the lock, and the
     * lock is where the client gets the case id. Without it the decision becomes
     * unreadable at the exact moment it takes effect.
     */
    @Test
    fun `a won appeal is still readable once the lock it lifted is gone`() {
        val appeal =
            TribunalCase(
                id = 1600L,
                type = TribunalCaseType.ENGINE_ASSISTANCE,
                accusedNickname = "winged004",
                status = CaseStatus.RESOLVED,
                verdict = Verdict.NOT_GUILTY,
                appealOfCaseId = 1531L,
                openedAt = Date(),
                resolvedAt = Date(),
            )

        given(caseRepository.findFirstByAccusedNicknameAndAppealOfCaseIdIsNotNullOrderByOpenedAtDesc("winged004"))
            .willReturn(appeal)
        given(caseRepository.findById(1531L))
            .willReturn(Optional.of(convicted().copy(overturnedAt = Date(1_700_000_000_000), overturnedByCaseId = 1600L)))
        given(caseRepository.existsByAppealOfCaseId(1531L)).willReturn(true)
        given(caseRepository.findByAppealOfCaseId(1531L)).willReturn(appeal)
        given(voteRepository.findAllByCaseId(1600L)).willReturn(emptyList())

        val state = service.myLatestAppeal("winged004")

        assertThat(state?.originalCaseId).isEqualTo(1531L)
        assertThat(state?.appealCaseId).isEqualTo(1600L)
        assertThat(state?.appealOutcome).isEqualTo(Verdict.NOT_GUILTY)
        assertThat(state?.overturnedAt).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a player who never appealed has no latest appeal`() {
        given(caseRepository.findFirstByAccusedNicknameAndAppealOfCaseIdIsNotNullOrderByOpenedAtDesc("winged004"))
            .willReturn(null)

        assertThat(service.myLatestAppeal("winged004")).isNull()
    }

    // ------------------------- what the accused filed, and what was taken (EG-577)

    private fun filedAppeal(statement: String?) =
        TribunalCase(
            id = 1600L,
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            accusedNickname = "winged004",
            status = CaseStatus.OPEN,
            appealOfCaseId = 1531L,
            statement = statement,
            openedAt = Date(),
            closesAt = Date(),
        )

    /** What case 1531's verdict paid: 10.50 to the victim, 9.50 of it clawed back off winged004. */
    private fun refundOf1531(returnedAt: Date?) =
        FairPlayRefund(
            id = 40L,
            caseId = 1531L,
            gameId = "g1",
            roundNumber = 1,
            victim = User(id = 3L, email = "v@example.com", nickname = "victim", roles = listOf(UserRole.USER)),
            offenderUserId = 9L,
            stakeAmount = BigDecimal("10.00"),
            feeAmount = BigDecimal("0.50"),
            refundedAmount = BigDecimal("10.50"),
            clawedBackAmount = BigDecimal("9.50"),
            platformCoveredAmount = BigDecimal("1.00"),
            paidAt = Date(1_690_000_000_000),
            clawbackReturnedAt = returnedAt,
        )

    private fun givenAppealed(statement: String?) {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(convicted()))
        given(caseRepository.existsByAppealOfCaseId(1531L)).willReturn(true)
        given(caseRepository.findByAppealOfCaseId(1531L)).willReturn(filedAppeal(statement))
        given(voteRepository.findAllByCaseId(1600L)).willReturn(emptyList())
    }

    /** The accused reads back what they sent, from the server, however long ago they sent it. */
    @Test
    fun `the appeal state carries the statement the accused filed`() {
        givenAppealed("The preparation file predates the game by a month, and I can show it.")

        assertThat(service.appealState(1531L, "winged004").statement)
            .isEqualTo("The preparation file predates the game by a month, and I can show it.")
    }

    @Test
    fun `the appeal state says what the verdict clawed back, while it stands`() {
        givenAppealed("statement")
        given(refundRepository.findByCaseId(1531L)).willReturn(refundOf1531(returnedAt = null))

        val state = service.appealState(1531L, "winged004")

        assertThat(state.clawedBackAmount).isEqualByComparingTo("9.50")
        assertThat(state.clawbackReturnedAt).isNull()
    }

    @Test
    fun `the appeal state says when an overturn gave the clawback back`() {
        givenAppealed("statement")
        given(refundRepository.findByCaseId(1531L)).willReturn(refundOf1531(returnedAt = Date(1_700_000_000_000)))

        val state = service.appealState(1531L, "winged004")

        assertThat(state.clawedBackAmount).isEqualByComparingTo("9.50")
        assertThat(state.clawbackReturnedAt).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `with no appeal filed and no refund paid there is no statement and no clawback`() {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(convicted()))
        given(caseRepository.existsByAppealOfCaseId(1531L)).willReturn(false)
        given(caseRepository.findByAppealOfCaseId(1531L)).willReturn(null)
        given(refundRepository.findByCaseId(1531L)).willReturn(null)

        val state = service.appealState(1531L, "winged004")

        assertThat(state.statement).isNull()
        assertThat(state.clawedBackAmount).isNull()
        assertThat(state.clawbackReturnedAt).isNull()
    }

    // --------------------------------------- the case's game in the archive (EG-576)

    private data class Round(
        override val gameId: String,
        override val roundNumber: Int,
        override val whiteNickname: String?,
        override val blackNickname: String?,
        override val timeBase: Int = 300_000,
        override val timeIncrement: Int = 3_000,
        override val stake: BigDecimal = BigDecimal("10.00"),
        override val playedAt: Long = 1_699_000_000_000,
    ) : CaseRoundRow

    /** A resolved engine case against winged004 on [round] of [gameId]. */
    private fun decidedOn(
        id: Long,
        gameId: String?,
        round: Int?,
    ) = TribunalCase(
        id = id,
        gameId = gameId,
        roundNumber = round,
        type = TribunalCaseType.ENGINE_ASSISTANCE,
        accusedNickname = "winged004",
        status = CaseStatus.RESOLVED,
        verdict = Verdict.GUILTY,
        penaltySummary = "−40 reputation · winnings from the flagged games returned",
        resolvedAt = Date(1_700_000_000_000),
    )

    private fun givenArchive(vararg cases: TribunalCase) {
        givenArchive(cases.toList())
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(emptyList())
    }

    @Test
    fun `an archived case names its game - the round, the opponent, the time control, the stake and when it was played`() {
        givenArchive(decidedOn(1531L, "g1", 2))
        given(gameRepository.findCaseRounds(listOf("g1"))).willReturn(
            listOf(
                Round("g1", 1, whiteNickname = "winged004", blackNickname = "kingslayer_x"),
                Round("g1", 2, whiteNickname = "kingslayer_x", blackNickname = "winged004", playedAt = 1_699_500_000_000),
            ),
        )

        assertThat(service.archive().items.single().game).isEqualTo(
            TribunalCaseGameDto(
                gameId = "g1",
                roundNumber = 2,
                opponentNickname = "kingslayer_x",
                timeBase = 300_000,
                timeIncrement = 3_000,
                stake = BigDecimal("10.00"),
                playedAt = 1_699_500_000_000,
            ),
        )
    }

    /** Every rematch swaps the colours (EG-501): the opponent is read off the round, from either side. */
    @Test
    fun `the opponent is whoever sat across from the accused in that round, white or black`() {
        givenArchive(decidedOn(1531L, "g1", 1))
        given(gameRepository.findCaseRounds(listOf("g1"))).willReturn(
            listOf(
                Round("g1", 1, whiteNickname = "winged004", blackNickname = "kingslayer_x"),
                Round("g1", 2, whiteNickname = "queens_gambit_irl", blackNickname = "winged004"),
            ),
        )

        assertThat(service.archive().items.single().game?.opponentNickname).isEqualTo("kingslayer_x")
    }

    @Test
    fun `a case with no game, or whose round is not on record, has no game`() {
        givenArchive(decidedOn(1531L, null, null), decidedOn(1532L, "g1", 3))
        given(gameRepository.findCaseRounds(listOf("g1"))).willReturn(
            listOf(Round("g1", 1, whiteNickname = "winged004", blackNickname = "kingslayer_x")),
        )

        assertThat(service.archive().items.map { it.game }).containsExactly(null, null)
    }

    @Test
    fun `an archive with no game in it asks for none`() {
        givenArchive(decidedOn(1531L, null, null))

        assertThat(service.archive().items.single().game).isNull()
        verify(gameRepository, never()).findCaseRounds(nn(any()))
    }

    @Test
    fun `the archive reads the games of all its cases in one query`() {
        givenArchive(decidedOn(1L, "g1", 1), decidedOn(2L, "g2", 1), decidedOn(3L, "g1", 2), decidedOn(4L, null, null))
        given(gameRepository.findCaseRounds(nn(any()))).willReturn(
            listOf(
                Round("g1", 1, whiteNickname = "winged004", blackNickname = "a"),
                Round("g1", 2, whiteNickname = "b", blackNickname = "winged004"),
                Round("g2", 1, whiteNickname = "c", blackNickname = "winged004"),
            ),
        )

        val archive = service.archive().items

        @Suppress("UNCHECKED_CAST")
        val asked = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<String>>

        verify(gameRepository, times(1)).findCaseRounds(nn(asked.capture()))
        assertThat(asked.value).containsExactlyInAnyOrder("g1", "g2")
        assertThat(archive.map { it.game?.opponentNickname }).containsExactly("a", "c", "b", null)
    }

    @Test
    fun `one archived case names its game too`() {
        given(caseRepository.findById(1531L)).willReturn(Optional.of(decidedOn(1531L, "g1", 1)))
        given(voteRepository.findAllByCaseIdIn(listOf(1531L))).willReturn(emptyList())
        given(gameRepository.findCaseRounds(listOf("g1"))).willReturn(
            listOf(Round("g1", 1, whiteNickname = "winged004", blackNickname = "kingslayer_x")),
        )

        assertThat(service.archivedCase(1531L).game?.opponentNickname).isEqualTo("kingslayer_x")
    }

    /**
     * The archive is public. The detector's figures go to the assigned panel
     * through the dossier and nowhere else, so the game a case names carries
     * none of them — no engine match, no accuracy.
     */
    @Test
    fun `the case's game carries no engine figure`() {
        assertThat(TribunalCaseGameDto::class.java.declaredFields.filterNot { it.isSynthetic }.map { it.name })
            .containsExactlyInAnyOrder("gameId", "roundNumber", "opponentNickname", "timeBase", "timeIncrement", "stake", "playedAt")
    }

    /**
     * The archive's one read, as the keyset query takes it (EG-657).
     *
     * Real nulls rather than matchers: `eq()` and `isNull()` hand Kotlin a
     * platform type it treats as non-null, and the stub dies on the way in.
     * These tests are about what a case says, not about paging, so this stubs
     * the first page and lets it be the whole archive.
     */
    private fun givenArchive(cases: List<TribunalCase>) {
        given(
            caseRepository.findArchivePage(
                status = CaseStatus.RESOLVED.name,
                from = null,
                to = null,
                cursorAt = null,
                cursorId = null,
                limit = TribunalQueryService.ARCHIVE_PAGE_SIZE + 1,
            ),
        ).willReturn(cases)
    }
}
