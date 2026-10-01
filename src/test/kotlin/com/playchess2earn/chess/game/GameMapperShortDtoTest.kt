package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import kotlin.reflect.full.memberProperties

/**
 * The short DTO is the terminal frame — the one the result screen reads the
 * payout breakdown and the ending from — and MapStruct fills it from the full
 * DTO by matching property names, with unmappedTargetPolicy = IGNORE.
 *
 * So a name that drifts between the two files produces nulls on exactly that
 * frame, at runtime, with no error at build time and no warning at run time.
 * This walks every property of the short DTO reflectively rather than listing
 * them, so a field added to one file and misnamed in the other fails here
 * instead of in front of a player who just lost a game.
 */
class GameMapperShortDtoTest {
    // The short mapping is a pure field copy; the collaborators are only reached
    // by the full-DTO mappings, so stubs are enough to construct the impl.
    private val mapper =
        GameMapperImpl(
            com.playchess2earn.chess.lobby
                .LobbyMapperImpl(
                    com.playchess2earn.chess.user
                        .UserMapperImpl(),
                ),
            GameMoveMapperImpl(),
        )

    private fun fullyPopulated() =
        StompGameDto(
            id = "g1",
            fen = "8/8/4k3/8/8/4K3/8/8 w - - 4 40",
            whitePlayerTime = 1_000,
            blackPlayerTime = 2_000,
            halfMoves = 4,
            fullMoves = 40,
            offerNickname = "alice",
            offerId = "6f1c0e2a",
            status = GameStatus.RESIGN,
            currentSide = GameSide.WHITE,
            winnerSide = GameSide.BLACK,
            currentRoundNumber = 1,
            rematchOffered = true,
            whitePlayerScore = 2,
            blackPlayerScore = 1,
            whiteRatingDelta = -8,
            blackRatingDelta = 8,
            stakeAmount = BigDecimal("10"),
            rakeAmount = BigDecimal("0.50"),
            settled = true,
            disconnectGraceSeconds = 60,
            settlementRakeBps = 500,
            firstMoveDueAt = 1_790_000_030_000,
            firstMoveSeconds = 30,
            concludedBy = "alice",
            conclusionReason = GameConclusionReason.RESIGNATION,
            lastMove =
                com.playchess2earn.chess.game.dto.StompGameMoveDto(
                    fromSquare = "e2",
                    toSquare = "e4",
                    san = "e4",
                    uci = "e2e4",
                    time = 1L,
                    number = 1,
                ),
            evaluation =
                com.playchess2earn.chess.shared.chess.PositionEvaluationDto(
                    cp = 12,
                    depth = 20,
                    bestMove = "e2e4",
                    engine = "fairy-stockfish",
                ),
        )

    @Test
    @GameRule("GR-FRAME-06")
    fun `every field the short frame declares survives the mapping`() {
        val short = mapper.mapToStompShortDto(fullyPopulated())

        val nulled =
            StompGameShortDto::class
                .memberProperties
                .filter { it.get(short) == null }
                .map { it.name }

        assertThat(nulled)
            .`as`("properties MapStruct silently left null — check the name against StompGameDto")
            .isEmpty()
    }

    @Test
    @GameRule("GR-SCORE-02")
    fun `the series score travels on the terminal frame`() {
        // The result card's headline figure; it used to read whatever the
        // subscribe-time frame had, because the frame that ended the round
        // carried no score at all.
        val short = mapper.mapToStompShortDto(fullyPopulated())

        assertThat(short.whitePlayerScore).isEqualTo(2)
        assertThat(short.blackPlayerScore).isEqualTo(1)
    }

    @Test
    fun `the ending travels on the terminal frame`() {
        val short = mapper.mapToStompShortDto(fullyPopulated())

        assertThat(short.concludedBy).isEqualTo("alice")
        assertThat(short.conclusionReason).isEqualTo(GameConclusionReason.RESIGNATION)
    }
}
