package com.playchess2earn.chess.tournament

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Who plays whom.
 *
 * Pure, so every rule is provable without a database — which matters, because a
 * bad pairing is a game somebody played for money.
 */
class TournamentPairerTest {
    @Test
    fun anEmptyPoolPairsNobody() {
        assertThat(TournamentPairer.pair(emptyList())).isEmpty()
    }

    @Test
    fun oneWaitingPlayerPairsNobody() {
        assertThat(TournamentPairer.pair(listOf(candidate(1)))).isEmpty()
    }

    @Test
    fun adjacentPlayersInTheStandingsAreDrawnTogether() {
        // The pool arrives in standings order, so the leaders meet the leaders.
        val pairs = TournamentPairer.pair((1L..4L).map { candidate(it) })

        assertThat(pairs).hasSize(2)
        assertThat(pairs[0].let { setOf(it.whiteUserId, it.blackUserId) }).isEqualTo(setOf(1L, 2L))
        assertThat(pairs[1].let { setOf(it.whiteUserId, it.blackUserId) }).isEqualTo(setOf(3L, 4L))
    }

    @Test
    fun anOddPlayerIsLeftInThePoolRatherThanPairedTwice() {
        val pairs = TournamentPairer.pair((1L..5L).map { candidate(it) })
        val paired = pairs.flatMap { listOf(it.whiteUserId, it.blackUserId) }

        assertThat(pairs).hasSize(2)
        assertThat(paired).hasSize(4).doesNotHaveDuplicates()
    }

    @Test
    fun aPlayerIsNotGivenTheOpponentTheyJustPlayed() {
        val pairs =
            TournamentPairer.pair(
                (1L..4L).map { candidate(it) },
                recentOpponents = mapOf(1L to setOf(2L), 2L to setOf(1L)),
            )

        assertThat(pairs.first().let { setOf(it.whiteUserId, it.blackUserId) })
            .isEqualTo(setOf(1L, 3L))
    }

    @Test
    fun theDodgeWalksPastSeveralRematchesWhileInsideItsLookahead() {
        val avoid = (2L..3L).toSet()

        val pairs =
            TournamentPairer.pair(
                (1L..6L).map { candidate(it) },
                recentOpponents = mapOf(1L to avoid),
            )

        assertThat(pairs.first().let { setOf(it.whiteUserId, it.blackUserId) })
            .isEqualTo(setOf(1L, 4L))
    }

    @Test
    fun pastTheLookaheadTheNearestOpponentWinsEvenIfItIsARematch() {
        // The scan is bounded so pairing stays linear in the field. Once the
        // whole lookahead is a rematch the alternative is a game several places
        // off in the standings, which is the worse chess — and with the default
        // one-opponent memory this case does not arise at all.
        val avoid = (2L..(1L + TournamentPairer.LOOKAHEAD)).toSet()

        val pairs =
            TournamentPairer.pair(
                (1L..6L).map { candidate(it) },
                recentOpponents = mapOf(1L to avoid),
            )

        assertThat(pairs.first().let { setOf(it.whiteUserId, it.blackUserId) })
            .isEqualTo(setOf(1L, 2L))
    }

    @Test
    fun everyoneHavingPlayedEveryoneStillPairsRatherThanStalling() {
        // In a small field the memory covers the whole pool. Refusing to pair
        // would stop the arena; a rematch is better than an idle player.
        val pairs =
            TournamentPairer.pair(
                listOf(candidate(1), candidate(2)),
                recentOpponents = mapOf(1L to setOf(2L), 2L to setOf(1L)),
            )

        assertThat(pairs).hasSize(1)
    }

    @Test
    fun whiteGoesToWhoeverHasHadItLessOften() {
        val pairs =
            TournamentPairer.pair(
                listOf(candidate(1, whiteCount = 3), candidate(2, whiteCount = 1)),
            )

        assertThat(pairs.single().whiteUserId).isEqualTo(2L)
    }

    @Test
    fun anExactColourTieBreaksOnGamesPlayedThenDeterministicallyOnId() {
        // Two nodes reaching the same tick must not disagree about who is white.
        val byGames =
            TournamentPairer.pair(
                listOf(
                    candidate(7, whiteCount = 2, gamesPlayed = 5),
                    candidate(9, whiteCount = 2, gamesPlayed = 3),
                ),
            )

        val byId =
            TournamentPairer.pair(
                listOf(
                    candidate(9, whiteCount = 2, gamesPlayed = 4),
                    candidate(7, whiteCount = 2, gamesPlayed = 4),
                ),
            )

        assertThat(byGames.single().whiteUserId).isEqualTo(9L)
        assertThat(byId.single().whiteUserId).isEqualTo(7L)
    }

    @Test
    fun nobodyIsPairedTwiceInOneTick() {
        val pairs = TournamentPairer.pair((1L..20L).map { candidate(it) })
        val paired = pairs.flatMap { listOf(it.whiteUserId, it.blackUserId) }

        assertThat(paired).hasSize(20).doesNotHaveDuplicates()
    }

    private fun candidate(
        userId: Long,
        whiteCount: Int = 0,
        gamesPlayed: Int = 0,
    ) = TournamentCandidate(userId = userId, whiteCount = whiteCount, gamesPlayed = gamesPlayed)
}
