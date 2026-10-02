package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The series score, the one definition every screen reads (EG-445): a round is
 * one win for the player who won it — whichever colour they had, since every
 * rematch swaps them (EG-501) — and nothing for anybody when it was drawn,
 * voided or taken out by a fair-play verdict.
 */
class SeriesScoreTest {
    private val alice = 1L
    private val bob = 2L

    private fun round(
        status: GameStatus,
        winner: GameSide?,
        white: Long = alice,
        black: Long = bob,
        isAnnulled: Boolean = false,
    ) = RoundOutcome(status, winner, white, black, isAnnulled)

    @Test
    fun `a win counts for the player who won it, whichever colour they had`() {
        val wins =
            SeriesScore.winsByPlayer(
                listOf(
                    round(GameStatus.RESIGN, GameSide.WHITE),
                    // The rematch swapped the colours: bob white, and alice won as black.
                    round(GameStatus.FINISH, GameSide.BLACK, white = bob, black = alice),
                ),
            )

        assertThat(wins).isEqualTo(mapOf(alice to 2))
    }

    @Test
    fun `a draw credits neither side`() {
        assertThat(SeriesScore.winsByPlayer(listOf(round(GameStatus.DRAW, null)))).isEmpty()
    }

    @Test
    fun `a voided round credits nobody, whatever it says about a winner`() {
        assertThat(SeriesScore.winsByPlayer(listOf(round(GameStatus.CANCEL, GameSide.WHITE)))).isEmpty()
    }

    @Test
    fun `a round not over yet credits nobody`() {
        assertThat(SeriesScore.winsByPlayer(listOf(round(GameStatus.PROGRESS, null)))).isEmpty()
    }

    @Test
    fun `a timeout and a forfeit are wins for the other side`() {
        val wins =
            SeriesScore.winsByPlayer(
                listOf(
                    round(GameStatus.TIMEOUT, GameSide.BLACK),
                    round(GameStatus.FORFEIT, GameSide.BLACK),
                ),
            )

        assertThat(wins).isEqualTo(mapOf(bob to 2))
    }

    @Test
    fun `an annulled round credits nobody`() {
        assertThat(SeriesScore.winsByPlayer(listOf(round(GameStatus.RESIGN, GameSide.WHITE, isAnnulled = true)))).isEmpty()
    }
}
