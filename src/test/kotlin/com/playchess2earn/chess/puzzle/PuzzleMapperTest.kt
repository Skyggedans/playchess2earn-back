package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * The mode card's DTO.
 *
 * The mapper is hand-written so that nothing is copied silently — which cuts
 * both ways: a field can just as silently never be set. `popular` and
 * `available` are the two flags the card decides its look by, so each is
 * pinned against the input that drives it.
 */
class PuzzleMapperTest {
    private val mapper = PuzzleMapper(PuzzleProperties(), mock(PuzzleRatingService::class.java))

    @Test
    fun `a mode in the popular set wears the badge`() {
        val dto = mapper.toModeDto(PuzzleMode.DUEL, isPaidEnabled = true, popular = setOf(PuzzleMode.DUEL))

        assertThat(dto.popular).isTrue()
    }

    @Test
    fun `a mode outside the popular set does not`() {
        val dto = mapper.toModeDto(PuzzleMode.RACE, isPaidEnabled = true, popular = setOf(PuzzleMode.DUEL))

        assertThat(dto.popular).isFalse()
    }

    @Test
    fun `nothing is popular when nothing is measured`() {
        assertThat(PuzzleMode.entries.map { mapper.toModeDto(it, isPaidEnabled = true, popular = emptySet()) })
            .noneMatch { it.popular }
    }

    @Test
    fun `popularity does not make a switched-off paid mode available`() {
        val dto = mapper.toModeDto(PuzzleMode.DUEL, isPaidEnabled = false, popular = setOf(PuzzleMode.DUEL))

        assertThat(dto.available).isFalse()
        assertThat(dto.popular).isTrue()
    }

    @Test
    fun `availability is untouched by the popular set`() {
        val free = mapper.toModeDto(PuzzleMode.FREE, isPaidEnabled = false, popular = emptySet())
        val duel = mapper.toModeDto(PuzzleMode.DUEL, isPaidEnabled = true, popular = emptySet())

        assertThat(free.available).isTrue()
        assertThat(duel.available).isTrue()
        assertThat(duel.seats).isEqualTo(2)
        assertThat(duel.stakes).isNotEmpty()
    }

    @Test
    fun `a disguised attempt is served in its own frame, side to move included`() {
        val user = com.playchess2earn.chess.user.User(id = 1L, email = "a@b.c", nickname = "p1", roles = emptyList())
        val session = PuzzleSession(id = "s1", mode = PuzzleMode.RUSH, status = PuzzleSessionStatus.RUNNING)
        val puzzle =
            Puzzle(
                lichessId = "x",
                fen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1",
                solutionUci = "a1a8",
                plyCount = 1,
                rating = 1200,
                ratingDev = 80,
                sortKey = 0.1,
            )
        val attempt =
            PuzzleAttempt(
                player = PuzzleSessionPlayer(session = session, user = user),
                puzzle = puzzle,
                user = user,
                ordinal = 0,
                servedAt = java.time.Instant.now(),
                transform = PuzzleTransform.FLIP_COLOURS,
            )

        val dto = mapper.toServeDto(attempt, session)

        assertThat(dto.fen).isEqualTo("r5k1/8/8/8/8/8/5PPP/6K1 b - - 0 1")
        assertThat(dto.sideToMove).isEqualTo("black")
    }

    @Test
    fun `a seat whose winnings are under review says so beside the amount`() {
        val viewer = com.playchess2earn.chess.user.User(id = 1L, email = "a@b.c", nickname = "p1", roles = emptyList())
        val session = PuzzleSession(id = "s1", mode = PuzzleMode.DUEL, status = PuzzleSessionStatus.SETTLED)
        val seat =
            PuzzleSessionPlayer(
                session = session,
                user = viewer,
                outcome = PuzzlePlayerOutcome.WON,
                payout = java.math.BigDecimal("18.00"),
                payoutStatus = PuzzlePayoutStatus.UNDER_REVIEW,
            )

        val dto = mapper.toSessionDto(session, listOf(seat), viewer, current = null).players.single()

        assertThat(dto.payoutStatus).isEqualTo(PuzzlePayoutStatus.UNDER_REVIEW)
        assertThat(dto.payout).isEqualByComparingTo("18.00")

        val json = com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(dto)

        assertThat(json).contains("\"payoutStatus\":\"UNDER_REVIEW\"")
    }
}
