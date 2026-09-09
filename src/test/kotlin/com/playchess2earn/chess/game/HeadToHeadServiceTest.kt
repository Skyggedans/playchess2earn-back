package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Pageable
import java.time.Instant

/**
 * The part of the panel SQL is not asked to answer: putting each player back in
 * their own column.
 *
 * Colours swap between rematches, so half the rows of a well-matched pair
 * arrive the other way round. Every case here is one somebody gets wrong once —
 * a swapped board scored for the wrong side, a swapped board's rating shown
 * against the wrong name, a draw counted as nothing rather than as half.
 */
class HeadToHeadServiceTest {
    private val zoe = 7L
    private val rook = 9L

    @Test
    fun `a draw is half a point to each, which is what makes the score fractional`() {
        val service = service(
            tallies = listOf(HeadToHeadTally(zoe, GameSide.WHITE, 2), HeadToHeadTally(zoe, null, 1)),
        )

        val h2h = service.forGame("m1")

        assertThat(h2h.whiteScore).isCloseTo(2.5, within(0.001))
        assertThat(h2h.blackScore).isCloseTo(0.5, within(0.001))
        assertThat(h2h.boards).isEqualTo(3)
    }

    @Test
    fun `a board played with the colours swapped is scored for the right player`() {
        // rook sat white and won it — from the watched board's seats that is a
        // point for black, not for white.
        val service = service(tallies = listOf(HeadToHeadTally(rook, GameSide.WHITE, 3)))

        val h2h = service.forGame("m1")

        assertThat(h2h.whiteScore).isCloseTo(0.0, within(0.001))
        assertThat(h2h.blackScore).isCloseTo(3.0, within(0.001))
    }

    @Test
    fun `a swapped row's ratings follow the player, not the seat`() {
        val service = service(
            boards = listOf(
                board(
                    whitePlayerId = rook,
                    winner = GameSide.WHITE,
                    whiteDelta = 14,
                    whiteAfter = 1614,
                    blackDelta = -14,
                    blackAfter = 1486,
                ),
            ),
        )

        val row = service.forGame("m1").rounds.single()

        // rook won from the white seat of that board, so in this board's terms
        // black won it, and black's column carries rook's numbers.
        assertThat(row.whiteScore).isCloseTo(0.0, within(0.001))
        assertThat(row.whiteRatingAfter).isEqualTo(1486)
        assertThat(row.whiteRatingDelta).isEqualTo(-14)
        assertThat(row.blackRatingAfter).isEqualTo(1614)
        assertThat(row.blackRatingDelta).isEqualTo(14)
    }

    @Test
    fun `an aligned row is passed straight through`() {
        val service = service(
            boards = listOf(
                board(
                    whitePlayerId = zoe,
                    winner = GameSide.WHITE,
                    whiteDelta = 8,
                    whiteAfter = 1508,
                    blackDelta = -8,
                    blackAfter = 1492,
                ),
            ),
        )

        val row = service.forGame("m1").rounds.single()

        assertThat(row.whiteScore).isCloseTo(1.0, within(0.001))
        assertThat(row.whiteRatingAfter).isEqualTo(1508)
        assertThat(row.blackRatingDelta).isEqualTo(-8)
        assertThat(row.playedAt).isEqualTo(Instant.parse("2026-09-01T10:00:00Z").toEpochMilli())
    }

    @Test
    fun `a board played before the numbers were recorded stays blank rather than guessed`() {
        val service = service(boards = listOf(board(whitePlayerId = zoe, winner = GameSide.BLACK)))

        val row = service.forGame("m1").rounds.single()

        assertThat(row.whiteScore).isCloseTo(0.0, within(0.001))
        assertThat(row.whiteRatingAfter).isNull()
        assertThat(row.whiteRatingDelta).isNull()
        assertThat(row.blackRatingAfter).isNull()
    }

    @Test
    fun `a seat still empty has no pairing to look up`() {
        val service = service(seats = HeadToHeadSeats(zoe, "zugzwang_zoe", null, null))

        val h2h = service.forGame("m1")

        assertThat(h2h.whiteNickname).isEqualTo("zugzwang_zoe")
        assertThat(h2h.boards).isZero()
        assertThat(h2h.rounds).isEmpty()
    }

    @Test
    fun `an unknown board is empty, not an error`() {
        val service = service(seats = null)

        assertThat(service.forGame("nope").boards).isZero()
    }

    private fun service(
        seats: HeadToHeadSeats? = HeadToHeadSeats(zoe, "zugzwang_zoe", rook, "rook_lift"),
        boards: List<HeadToHeadRound> = emptyList(),
        tallies: List<HeadToHeadTally> = emptyList(),
    ) = HeadToHeadService(FakeHeadToHeadRepository(seats, boards, tallies))

    @Suppress("LongParameterList")
    private fun board(
        whitePlayerId: Long,
        winner: GameSide?,
        whiteDelta: Int? = null,
        whiteAfter: Int? = null,
        blackDelta: Int? = null,
        blackAfter: Int? = null,
    ) = HeadToHeadRound(
        gameId = "m1",
        roundNumber = 1,
        endedAt = Instant.parse("2026-09-01T10:00:00Z"),
        winnerSide = winner,
        whitePlayerId = whitePlayerId,
        whiteRatingDelta = whiteDelta,
        whiteRatingAfter = whiteAfter,
        blackRatingDelta = blackDelta,
        blackRatingAfter = blackAfter,
    )
}

private class FakeHeadToHeadRepository(
    private val seats: HeadToHeadSeats?,
    private val boards: List<HeadToHeadRound>,
    private val tallies: List<HeadToHeadTally>,
) : HeadToHeadRepository {
    override fun findSeats(gameId: String): HeadToHeadSeats? = seats

    override fun findBoards(
        playerId: Long,
        opponentId: Long,
        statuses: List<GameStatus>,
        pageable: Pageable,
    ): List<HeadToHeadRound> = boards

    override fun tally(
        playerId: Long,
        opponentId: Long,
        statuses: List<GameStatus>,
    ): List<HeadToHeadTally> = tallies
}
