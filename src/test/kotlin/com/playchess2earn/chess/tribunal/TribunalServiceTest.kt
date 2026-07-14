package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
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
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val reputationService = mock(ReputationService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val props = TribunalProperties() // window 48h, panel 5, threshold 4, rationale 20

    private val service = TribunalService(
        caseRepository, voteRepository, moderatorService, userRepository,
        gameRepository, reputationService, eventPublisher, props,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val validRationale = "This clearly proves the violation beyond doubt."

    private fun openCaseEntity(type: TribunalCaseType = TribunalCaseType.ENGINE_ASSISTANCE) = TribunalCase(
        id = 1L,
        gameId = "g1",
        type = type,
        accusedNickname = "accused",
        status = CaseStatus.OPEN,
    )

    private fun sealed(nickname: String, choice: VoteChoice) =
        TribunalVote(caseId = 1L, reviewerNickname = nickname, vote = choice, sealedAt = Date())

    private fun accusedUser() =
        User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    @Test
    fun openCaseAssignsFiveReviewersExcludingTheAccusedAndRecentOpponents() {
        given(moderatorService.moderatorNicknames())
            .willReturn(listOf("accused", "opp1", "m1", "m2", "m3", "m4", "m5"))
        given(gameRepository.findOpponentNicknamesSince(nn(anyString()), nn(any(Date::class.java))))
            .willReturn(listOf("opp1"))
        given(caseRepository.save(nn(any(TribunalCase::class.java)))).willReturn(openCaseEntity())
        given(userRepository.findByNickname(nn(anyString()))).willReturn(accusedUser())

        service.openEngineAssistanceCase(gameId = "g1", accusedNickname = "accused", evidence = "94% match", stake = null)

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
            7L, -40, "Engine assistance confirmed by Tribunal", ReputationSource.TRIBUNAL, 1L, null,
        )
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
}
