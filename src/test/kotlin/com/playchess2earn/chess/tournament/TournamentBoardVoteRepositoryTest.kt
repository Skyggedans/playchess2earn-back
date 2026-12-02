package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The crowd's votes on live boards (EG-870): one per account per board, and a
 * second never raises, so a double tap cannot turn into a 409 the way a
 * save-and-catch once did for page visits.
 */
class TournamentBoardVoteRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var votes: TournamentBoardVoteRepository

    @Test
    fun `a second vote by the same account on the same board changes nothing and does not throw`() {
        assertThat(votes.castVote("arena-1", "g1", 7L, "WHITE")).isEqualTo(1)
        assertThat(votes.castVote("arena-1", "g1", 7L, "BLACK")).isZero()

        assertThat(votes.tally(listOf("g1"))).containsExactly(TournamentBoardVoteCount("g1", "WHITE", 1))
        assertThat(votes.findPicks(7L, listOf("g1"))).containsExactly(TournamentBoardVoteOwnPick("g1", "WHITE"))
    }

    @Test
    fun `the tally counts each pick per board, for the boards asked about only`() {
        votes.castVote("arena-1", "g1", 1L, "WHITE")
        votes.castVote("arena-1", "g1", 2L, "WHITE")
        votes.castVote("arena-1", "g1", 3L, "DRAW")
        votes.castVote("arena-1", "g2", 1L, "BLACK")
        votes.castVote("arena-1", "g3", 1L, "BLACK")

        assertThat(votes.tally(listOf("g1", "g2"))).containsExactlyInAnyOrder(
            TournamentBoardVoteCount("g1", "WHITE", 2),
            TournamentBoardVoteCount("g1", "DRAW", 1),
            TournamentBoardVoteCount("g2", "BLACK", 1),
        )
    }

    @Test
    fun `an account's own picks are its own`() {
        votes.castVote("arena-1", "g1", 1L, "WHITE")
        votes.castVote("arena-1", "g1", 2L, "DRAW")

        assertThat(votes.findPicks(2L, listOf("g1", "g2"))).containsExactly(TournamentBoardVoteOwnPick("g1", "DRAW"))
    }
}
