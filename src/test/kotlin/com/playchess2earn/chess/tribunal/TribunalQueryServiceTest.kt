package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.FairPlayQueryService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Date
import java.util.Optional

class TribunalQueryServiceTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val fairPlayQueryService = mock(FairPlayQueryService::class.java)

    private val service =
        TribunalQueryService(
            caseRepository,
            voteRepository,
            moderatorService,
            userRepository,
            fairPlayQueryService,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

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
        given(caseRepository.findAllByStatusOrderByResolvedAtDesc(CaseStatus.RESOLVED)).willReturn(listOf(resolved))
        given(voteRepository.findAllByCaseIdIn(nn(any()))).willReturn(
            listOf(
                TribunalVote(caseId = 2L, reviewerNickname = "m1", vote = VoteChoice.GUILTY, rationale = "clear", sealedAt = Date()),
                TribunalVote(caseId = 2L, reviewerNickname = "m2", vote = VoteChoice.NOT_GUILTY, rationale = "unsure", sealedAt = Date()),
            ),
        )
        given(moderatorService.accuracyPct(nn(anyString()))).willReturn(90)

        val dto = service.archive().single()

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
            EligibilitySnapshot(95, 90, 4101, 500, 60, 6),
        )
        given(moderatorService.accuracyPct("mod")).willReturn(94)
        given(moderatorService.reviewedCount("mod")).willReturn(117)

        val dto = service.moderatorStatus(9L)

        assertThat(dto.isModerator).isTrue()
        assertThat(dto.accuracyPct).isEqualTo(94)
        assertThat(dto.reviewedCount).isEqualTo(117)
        assertThat(dto.eligibility.meetsAll).isTrue()
        assertThat(dto.eligibility.gamesHave).isEqualTo(4101)
    }
}
