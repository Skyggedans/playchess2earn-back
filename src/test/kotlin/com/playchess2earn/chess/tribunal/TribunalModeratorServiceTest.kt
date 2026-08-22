package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserGameStats
import com.playchess2earn.chess.user.UserGameStatsProvider
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.Optional


class TribunalModeratorServiceTest {

    private val userRepository = mock(UserRepository::class.java)
    private val statsProvider = mock(UserGameStatsProvider::class.java)
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val props = TribunalModeratorProperties() // 90 rep / 500 games / 6 months
    private val service = TribunalModeratorService(
        userRepository, statsProvider, caseRepository, voteRepository, props,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(
        reputation: Int,
        roles: List<UserRole> = listOf(UserRole.USER),
        ageMonths: Int = 12,
    ): User = User(
        id = 1L,
        email = "u@example.com",
        nickname = "u",
        roles = roles,
        reputation = reputation,
    ).apply {
        createdAt = Date.from(Instant.now().minus(Duration.ofDays(ageMonths * 31L)))
    }

    private fun stub(user: User, games: Int) {
        given(userRepository.findById(1L)).willReturn(Optional.of(user))
        given(statsProvider.statsFor(1L)).willReturn(UserGameStats(0, games, 0))
    }

    @Test
    fun eligibleWhenEveryRequirementIsMet() {
        stub(user(90, ageMonths = 7), games = 500)

        assertThat(service.isEligible(1L)).isTrue()
    }

    @Test
    fun ineligibleJustBelowReputation() {
        stub(user(89, ageMonths = 7), games = 500)

        assertThat(service.isEligible(1L)).isFalse()
    }

    @Test
    fun ineligibleJustBelowGames() {
        stub(user(90, ageMonths = 7), games = 499)

        assertThat(service.isEligible(1L)).isFalse()
    }

    @Test
    fun ineligibleWhenAccountTooYoung() {
        stub(user(90, ageMonths = 5), games = 500)

        assertThat(service.isEligible(1L)).isFalse()
    }

    @Test
    fun becomeModeratorGrantsTheRoleWhenEligible() {
        stub(user(95, ageMonths = 12), games = 600)
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.getArgument(0) }

        service.becomeModerator(1L)

        val saved = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).save(nn(saved.capture()))
        assertThat(saved.value.roles).contains(UserRole.MODERATOR)
    }

    @Test
    fun becomeModeratorRejectsTheIneligible() {
        stub(user(80, ageMonths = 12), games = 600)

        assertThatThrownBy { service.becomeModerator(1L) }.isInstanceOf(ApiException::class.java)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun becomeModeratorIsIdempotentForAnExistingModerator() {
        stub(user(95, roles = listOf(UserRole.USER, UserRole.MODERATOR), ageMonths = 12), games = 600)

        service.becomeModerator(1L)

        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun accuracyIsAgreementWithConsensusExcludingAbstains() {
        val votes = listOf(
            sealedVote(1, VoteChoice.GUILTY),
            sealedVote(2, VoteChoice.GUILTY),
            sealedVote(3, VoteChoice.GUILTY),
            sealedVote(4, VoteChoice.GUILTY), // disagrees — case 4 is NOT_GUILTY
            sealedVote(5, VoteChoice.ABSTAIN), // excluded
            openVote(6, VoteChoice.GUILTY), // unsealed — excluded
        )
        given(voteRepository.findAllByReviewerNickname("mod")).willReturn(votes)
        given(caseRepository.findAllById(nn(any()))).willReturn(
            listOf(
                resolvedCase(1, Verdict.GUILTY),
                resolvedCase(2, Verdict.GUILTY),
                resolvedCase(3, Verdict.GUILTY),
                resolvedCase(4, Verdict.NOT_GUILTY),
            ),
        )

        assertThat(service.accuracyPct("mod")).isEqualTo(75) // 3 of 4
    }

    @Test
    fun accuracyIsNullWithoutJudgedVotes() {
        given(voteRepository.findAllByReviewerNickname("mod")).willReturn(emptyList())

        assertThat(service.accuracyPct("mod")).isNull()
    }

    /**
     * A case the sweeper closed reached its verdict because the clock ran out,
     * not because a panel agreed. Scoring anyone against it marks down the
     * reviewers who did turn up for the ones who did not.
     */
    @Test
    fun aTimedOutVerdictDoesNotCountAgainstAReviewersAccuracy() {
        given(voteRepository.findAllByReviewerNickname("mod")).willReturn(
            listOf(
                sealedVote(1, VoteChoice.GUILTY),
                sealedVote(2, VoteChoice.GUILTY), // "wrong", but only because nobody else voted
            ),
        )
        given(caseRepository.findAllById(nn(any()))).willReturn(
            listOf(
                resolvedCase(1, Verdict.GUILTY),
                resolvedCase(2, Verdict.NOT_GUILTY, timedOut = true),
            ),
        )

        assertThat(service.accuracyPct("mod")).isEqualTo(100)
    }

    private fun sealedVote(caseId: Long, choice: VoteChoice) =
        TribunalVote(caseId = caseId, reviewerNickname = "mod", vote = choice, sealedAt = Date())

    private fun openVote(caseId: Long, choice: VoteChoice) =
        TribunalVote(caseId = caseId, reviewerNickname = "mod", vote = choice, sealedAt = null)

    private fun resolvedCase(id: Long, verdict: Verdict, timedOut: Boolean = false) = TribunalCase(
        id = id,
        type = TribunalCaseType.CHAT_ABUSE,
        accusedNickname = "x",
        status = CaseStatus.RESOLVED,
        verdict = verdict,
        timedOut = timedOut,
    )
}
