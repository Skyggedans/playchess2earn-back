package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.tribunal.dto.AppealBlockReason
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Date

/**
 * What the tribunal tells the recording side about a game's video (EG-639).
 *
 * A recording carries the players' cameras and, soon, their screens — other
 * tabs, notifications, messages. So who may open one is not "any moderator",
 * a role anyone can earn: it is the panel of a case about that game and round,
 * and only while the case is open. And how long it is kept is a question about
 * case state, not a bucket rule: a case still deciding, or still open to
 * appeal, needs the video it is about.
 */
class RecordingReviewAdapterTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val appealPolicy = mock(TribunalAppealPolicy::class.java)

    private val adapter =
        RecordingReviewAdapter(
            cases = caseRepository,
            votes = voteRepository,
            appealPolicy = appealPolicy,
        )

    private val now = Date()

    private fun case(
        id: Long,
        gameId: String? = "g1",
        roundNumber: Int? = 2,
        status: CaseStatus = CaseStatus.OPEN,
        type: TribunalCaseType = TribunalCaseType.ENGINE_ASSISTANCE,
        verdict: Verdict? = null,
        appealOfCaseId: Long? = null,
    ): TribunalCase =
        TribunalCase(
            id = id,
            gameId = gameId,
            roundNumber = roundNumber,
            type = type,
            accusedNickname = "suspect",
            status = status,
            verdict = verdict,
            appealOfCaseId = appealOfCaseId,
        )

    private fun openOnG1(vararg cases: TribunalCase) {
        given(caseRepository.findAllByGameIdAndStatus("g1", CaseStatus.OPEN)).willReturn(cases.toList())
    }

    private fun seated(caseId: Long) {
        given(voteRepository.findByCaseIdAndReviewerNickname(caseId, "reviewer"))
            .willReturn(TribunalVote(caseId = caseId, reviewerNickname = "reviewer"))
    }

    private fun aboutG1AndG2(vararg cases: TribunalCase) {
        given(caseRepository.findAllByGameIdIn(listOf("g1", "g2"))).willReturn(cases.toList())
    }

    private fun held(): Set<String> = adapter.heldGameIds(listOf("g1", "g2"), now)

    @Test
    fun `a reviewer on an open case about the game may see its round`() {
        openOnG1(case(1L, roundNumber = 2))
        seated(1L)

        assertThat(adapter.sitsOnOpenPanel("reviewer", "g1", 2)).isTrue()
    }

    @Test
    fun `a whole-game case opens every round to its panel`() {
        // A case opened before cases named their round, or one about the game
        // as a whole: its panel judges every round, so it may watch every one.
        openOnG1(case(1L, roundNumber = null))
        seated(1L)

        assertThat(adapter.sitsOnOpenPanel("reviewer", "g1", 3)).isTrue()
    }

    @Test
    fun `a case about another round opens nothing`() {
        // Seated, but on round 1: round 2 of the same series is somebody else's
        // game as far as this panel is concerned.
        openOnG1(case(1L, roundNumber = 1))
        seated(1L)

        assertThat(adapter.sitsOnOpenPanel("reviewer", "g1", 2)).isFalse()
    }

    @Test
    fun `a moderator not on the panel may not see`() {
        // The role is self-serve, so holding it opens nothing by itself: there
        // is no vote row for this reviewer on the case.
        openOnG1(case(1L, roundNumber = 2))

        assertThat(adapter.sitsOnOpenPanel("reviewer", "g1", 2)).isFalse()
    }

    @Test
    fun `an open appeal opens the video to the appeal's panel`() {
        // An appeal is a case of its own with a fresh panel; it carries the
        // original's game and round, and its reviewers judge the same video.
        openOnG1(case(8L, roundNumber = 2, appealOfCaseId = 7L))
        seated(8L)

        assertThat(adapter.sitsOnOpenPanel("reviewer", "g1", 2)).isTrue()
    }

    @Test
    fun `a panelist of a case that has resolved may no longer see`() {
        // The vote row outlives the verdict, and the case may still hold the
        // video while it can be appealed. Neither reopens it to the panel that
        // decided it. Every lookup that could find the resolved case answers
        // with it, so only asking for OPEN cases keeps this reviewer out.
        val resolved = case(1L, roundNumber = 2, status = CaseStatus.RESOLVED, verdict = Verdict.GUILTY)

        openOnG1()
        given(caseRepository.findAllByGameIdAndStatus("g1", CaseStatus.RESOLVED)).willReturn(listOf(resolved))
        given(caseRepository.findAllByGameIdIn(listOf("g1"))).willReturn(listOf(resolved))
        seated(1L)

        assertThat(adapter.sitsOnOpenPanel("reviewer", "g1", 2)).isFalse()
    }

    @Test
    fun `an open or escalated case holds its game`() {
        // As the real policy would say of either: nothing to appeal yet. The
        // hold must come from the status itself, not from that answer.
        val open = case(1L, status = CaseStatus.OPEN)
        val escalated = case(2L, status = CaseStatus.ESCALATED)

        given(appealPolicy.blockReason(open, now)).willReturn(AppealBlockReason.NOT_RESOLVED)
        given(appealPolicy.blockReason(escalated, now)).willReturn(AppealBlockReason.NOT_RESOLVED)

        aboutG1AndG2(open)
        assertThat(held()).containsExactly("g1")

        aboutG1AndG2(escalated)
        assertThat(held()).containsExactly("g1")
    }

    @Test
    fun `a resolved case holds its game while it can still be appealed`() {
        val resolved = case(1L, status = CaseStatus.RESOLVED, verdict = Verdict.GUILTY)

        aboutG1AndG2(resolved)

        given(appealPolicy.blockReason(resolved, now)).willReturn(null)
        assertThat(held()).containsExactly("g1")

        // The window has closed: nothing can bring the case back, so nothing
        // needs the video any longer.
        given(appealPolicy.blockReason(resolved, now)).willReturn(AppealBlockReason.WINDOW_CLOSED)
        assertThat(held()).isEmpty()
    }

    @Test
    fun `a case with no game holds nothing`() {
        // A chat-abuse case names no game. The query compares game_id with the
        // ids it is given, which never equals a NULL; and should such a row
        // reach the adapter anyway, it has no game to hold.
        aboutG1AndG2(case(1L, gameId = null, roundNumber = null, type = TribunalCaseType.CHAT_ABUSE))

        assertThat(held()).isEmpty()
    }
}
