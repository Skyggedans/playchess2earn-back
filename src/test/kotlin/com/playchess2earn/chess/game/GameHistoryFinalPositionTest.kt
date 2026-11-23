package com.playchess2earn.chess.game

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.CASUAL
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.UNENFORCED
import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * A history row carries how its board ended (EG-814): the final position, the
 * last move played into it, how many moves it took and the rule that ended it
 * — what the profile's games table draws as a mini board on hover — plus the
 * opponent's title. All of it read off the round, so a series' rounds each
 * have their own.
 */
class GameHistoryFinalPositionTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    @Autowired private lateinit var history: GameHistoryRepository

    @Autowired private lateinit var bookmarks: GameBookmarkRepository

    private lateinit var fixture: StakedSeriesFixture
    private lateinit var service: GameHistoryService

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
        service = GameHistoryService(history, refunds, bookmarks)
    }

    @Test
    fun `a finished round carries its final position, last move, move count and how it ended`() {
        endRound(SERIES, 1, fen = SCHOLARS_MATE, reason = GameConclusionReason.CHECKMATE)
        moves(SERIES, 1, "e2e4", "e7e5", "d1h5", "b8c6", "f1c4", "g8f6", "h5f7")

        val round = rowsOf(fixture.zoe).single { it.id == SERIES && it.roundNumber == 1 }

        assertThat(round.finalFen).isEqualTo(SCHOLARS_MATE)
        assertThat(round.lastMove).isEqualTo("h5f7")
        // Seven plies is four moves: White's fourth is the mate.
        assertThat(round.moveCount).isEqualTo(4)
        assertThat(round.conclusionReason).isEqualTo(GameConclusionReason.CHECKMATE)
    }

    @Test
    fun `each round of a series has its own ending, not the match's last`() {
        endRound(SERIES, 1, fen = SCHOLARS_MATE, reason = GameConclusionReason.CHECKMATE)
        moves(SERIES, 1, "e2e4", "e7e5", "d1h5", "b8c6", "f1c4", "g8f6", "h5f7")
        endRound(SERIES, 2, fen = AFTER_E4, reason = GameConclusionReason.AGREEMENT)
        moves(SERIES, 2, "e2e4")

        val series = rowsOf(fixture.zoe).filter { it.id == SERIES }.associateBy { it.roundNumber }

        assertThat(series.getValue(2).finalFen).isEqualTo(AFTER_E4)
        assertThat(series.getValue(2).lastMove).isEqualTo("e2e4")
        assertThat(series.getValue(2).moveCount).isEqualTo(1)
        assertThat(series.getValue(2).conclusionReason).isEqualTo(GameConclusionReason.AGREEMENT)
        assertThat(series.getValue(1).lastMove).isEqualTo("h5f7")
    }

    @Test
    fun `a variant round keeps its own position, a crazyhouse pocket and a drop included`() {
        entityManager
            .createNativeQuery("update lobby set variant = 'CRAZY_HOUSE' where id = ?1")
            .setParameter(1, CASUAL)
            .executeUpdate()
        endRound(CASUAL, 1, fen = CRAZYHOUSE, reason = GameConclusionReason.RESIGNATION)
        moves(CASUAL, 1, "e2e4", "d7d5", "e4d5", "d8d5", "P@e4")

        val round = rowsOf(fixture.zoe).single { it.id == CASUAL }

        assertThat(round.variant).isEqualTo(GameVariant.CRAZY_HOUSE)
        assertThat(round.finalFen).isEqualTo(CRAZYHOUSE)
        assertThat(round.lastMove).isEqualTo("P@e4")
        assertThat(round.moveCount).isEqualTo(3)
        assertThat(round.conclusionReason).isEqualTo(GameConclusionReason.RESIGNATION)
    }

    @Test
    fun `a round with nothing on record reads as no position, no moves and no reason`() {
        val round = rowsOf(fixture.zoe).single { it.id == UNENFORCED }

        assertThat(round.finalFen).isNull()
        assertThat(round.lastMove).isNull()
        assertThat(round.moveCount).isZero()
        assertThat(round.conclusionReason).isNull()
    }

    @Test
    fun `the opponent's title rides along, and an untitled opponent has none`() {
        entityManager
            .createNativeQuery("update users set title = 'FM' where id = ?1")
            .setParameter(1, fixture.rook.id)
            .executeUpdate()

        assertThat(rowsOf(fixture.zoe).map { it.opponentTitle }).containsOnly("FM")
        assertThat(rowsOf(fixture.rook).map { it.opponentTitle }).containsOnly(null)
    }

    @Test
    fun `the new fields reach the wire under their own names, and an older client's row still reads`() {
        endRound(SERIES, 1, fen = SCHOLARS_MATE, reason = GameConclusionReason.CHECKMATE)
        moves(SERIES, 1, "e2e4", "e7e5", "d1h5", "b8c6", "f1c4", "g8f6", "h5f7")

        val row = rowsOf(fixture.zoe).single { it.id == SERIES && it.roundNumber == 1 }
        val json = ObjectMapper().valueToTree<JsonNode>(row)

        assertThat(json["finalFen"].asText()).isEqualTo(SCHOLARS_MATE)
        assertThat(json["lastMove"].asText()).isEqualTo("h5f7")
        assertThat(json["moveCount"].asInt()).isEqualTo(4)
        assertThat(json["conclusionReason"].asText()).isEqualTo("CHECKMATE")
        assertThat(json.has("opponentTitle")).isTrue()
    }

    private fun rowsOf(player: User): List<GameHistoryDto> = service.history(player.id!!)

    private fun endRound(
        gameId: String,
        round: Int,
        fen: String,
        reason: GameConclusionReason,
    ) {
        entityManager
            .createNativeQuery("update game_rounds set fen = ?1, conclusion_reason = ?2 where game_id = ?3 and number = ?4")
            .setParameter(1, fen)
            .setParameter(2, reason.name)
            .setParameter(3, gameId)
            .setParameter(4, round)
            .executeUpdate()
    }

    private fun moves(
        gameId: String,
        round: Int,
        vararg ucis: String,
    ) {
        val game = entityManager.find(Game::class.java, gameId)

        ucis.forEachIndexed { index, uci ->
            val isDrop = uci[1] == '@'

            entityManager.persist(
                GameMove(
                    gameId = gameId,
                    roundNumber = round,
                    number = index + 1,
                    game = game,
                    fromSquare = if (isDrop) null else uci.take(2),
                    toSquare = uci.takeLast(2),
                    piece = if (isDrop) uci[0] else 'P',
                    uci = uci,
                    side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                    time = index.toLong(),
                    isDrop = isDrop,
                    whitePlayerTime = 0,
                    blackPlayerTime = 0,
                ),
            )
        }

        entityManager.flush()
        entityManager.clear()
    }

    private companion object {
        const val SCHOLARS_MATE = "r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4"
        const val AFTER_E4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1"
        const val CRAZYHOUSE = "rnb1kbnr/ppp1pppp/8/3q4/4P3/8/PPPP1PPP/RNBQKBNR[p] b KQkq - 0 3"
    }
}
