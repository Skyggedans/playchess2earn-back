package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.springframework.data.domain.Pageable
import java.time.Instant

/**
 * The part of the panel SQL is not asked to answer: putting each player back in
 * their own column, and counting.
 *
 * Colours swap between rematches (EG-501), so half the rows of a well-matched
 * pair arrive the other way round. Both totals count wins and nothing else —
 * a draw, a voided round and one a fair-play verdict annulled count for nobody
 * (EG-445) — while each board keeps its own result, ½ and all.
 */
class HeadToHeadServiceTest {
    private val zoe = 7L
    private val rook = 9L

    @Test
    fun `a total counts wins and nothing else, so a draw adds to neither side`() {
        val service =
            service(
                outcomes =
                    listOf(
                        outcome(white = zoe, winner = GameSide.WHITE),
                        outcome(white = zoe, winner = GameSide.WHITE),
                        outcome(white = zoe, winner = null, status = GameStatus.DRAW),
                    ),
            )

        val h2h = service.forGame("m1")

        assertThat(h2h.whiteScore).isEqualTo(2.0)
        assertThat(h2h.blackScore).isEqualTo(0.0)
        assertThat(h2h.boards).isEqualTo(3)
    }

    @Test
    fun `a board played with the colours swapped is credited to the player who won it`() {
        // rook sat white and won it — from the watched board's seats that is a
        // win for black, not for white.
        val service = service(outcomes = List(3) { outcome(gameId = "m0", white = rook, winner = GameSide.WHITE) })

        val h2h = service.forGame("m1")

        assertThat(h2h.whiteScore).isEqualTo(0.0)
        assertThat(h2h.blackScore).isEqualTo(3.0)
    }

    @Test
    fun `this match counts its own rounds alone, all meetings count every one`() {
        val service =
            service(
                outcomes =
                    listOf(
                        outcome(gameId = "m1", white = zoe, winner = GameSide.WHITE),
                        outcome(gameId = "m0", white = rook, winner = GameSide.WHITE),
                        outcome(gameId = "m0", white = zoe, winner = GameSide.BLACK),
                    ),
            )

        val h2h = service.forGame("m1")

        assertThat(h2h.matchWhiteScore to h2h.matchBlackScore).isEqualTo(1 to 0)
        assertThat(h2h.whiteScore to h2h.blackScore).isEqualTo(1.0 to 2.0)
    }

    @Test
    fun `a round of this match played the other way round counts for the player who won it`() {
        // The rematch swapped the colours (EG-501): rook sat white in round 2
        // and won it — a point for black in the watched board's terms.
        val service =
            service(
                outcomes =
                    listOf(
                        outcome(gameId = "m1", white = zoe, winner = GameSide.WHITE),
                        outcome(gameId = "m1", white = rook, winner = GameSide.WHITE),
                    ),
            )

        val h2h = service.forGame("m1")

        assertThat(h2h.matchWhiteScore to h2h.matchBlackScore).isEqualTo(1 to 1)
    }

    @Test
    fun `an annulled board counts for nobody, and is still listed with its mark`() {
        val service =
            service(
                outcomes = listOf(outcome(white = zoe, winner = GameSide.WHITE, isAnnulled = true)),
                boards = listOf(board(whitePlayerId = zoe, winner = GameSide.WHITE, isAnnulled = true)),
            )

        val h2h = service.forGame("m1")

        assertThat(h2h.whiteScore to h2h.blackScore).isEqualTo(0.0 to 0.0)
        assertThat(h2h.matchWhiteScore to h2h.matchBlackScore).isEqualTo(0 to 0)
        assertThat(h2h.rounds.single().annulled).isTrue()
        // The board keeps its own result.
        assertThat(h2h.rounds.single().whiteScore).isEqualTo(1.0)
    }

    @Test
    fun `a swapped row's ratings follow the player, not the seat`() {
        val service =
            service(
                boards =
                    listOf(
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
        val service =
            service(
                boards =
                    listOf(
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
        outcomes: List<HeadToHeadOutcome> = emptyList(),
    ) = HeadToHeadService(FakeHeadToHeadRepository(seats, boards, outcomes))

    /** One finished board of the pair, seated as it was played. */
    private fun outcome(
        gameId: String = "m1",
        white: Long,
        winner: GameSide?,
        status: GameStatus = GameStatus.RESIGN,
        isAnnulled: Boolean = false,
    ) = HeadToHeadOutcome(
        gameId = gameId,
        status = status,
        winnerSide = winner,
        whitePlayerId = white,
        blackPlayerId = if (white == zoe) rook else zoe,
        annulledByCaseId = if (isAnnulled) 31L else null,
    )

    @Suppress("LongParameterList")
    private fun board(
        whitePlayerId: Long,
        winner: GameSide?,
        whiteDelta: Int? = null,
        whiteAfter: Int? = null,
        blackDelta: Int? = null,
        blackAfter: Int? = null,
        isAnnulled: Boolean = false,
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
        annulledByCaseId = if (isAnnulled) 31L else null,
    )
}

private class FakeHeadToHeadRepository(
    private val seats: HeadToHeadSeats?,
    private val boards: List<HeadToHeadRound>,
    private val outcomes: List<HeadToHeadOutcome>,
) : HeadToHeadRepository {
    override fun findSeats(gameId: String): HeadToHeadSeats? = seats

    override fun findBoards(
        playerId: Long,
        opponentId: Long,
        statuses: List<GameStatus>,
        pageable: Pageable,
    ): List<HeadToHeadRound> = boards

    override fun findOutcomes(
        playerId: Long,
        opponentId: Long,
        statuses: List<GameStatus>,
    ): List<HeadToHeadOutcome> = outcomes
}
