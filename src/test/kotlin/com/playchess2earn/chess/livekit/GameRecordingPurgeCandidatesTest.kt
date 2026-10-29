package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Which recordings the retention sweep reads, against Postgres (EG-639).
 *
 * Every other test of the sweep stubs [GameRecordingRepository], so the one
 * query that decides what is old enough to delete would never run. A round
 * whose egress never reported back has no end time and no key, and is found
 * by when its row was written instead; a purged row is never read again.
 */
class GameRecordingPurgeCandidatesTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var recordings: GameRecordingRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private val cutoff = now.minus(Duration.ofDays(30))

    @BeforeEach
    fun game() {
        val zoe = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)))
        val lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = true,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )
        val game =
            Game(
                id = "g1",
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            )

        entityManager.persist(lobby)
        entityManager.persist(game)
        // A recording row belongs to a round row (a key to game_rounds).
        (1..5).forEach { entityManager.persist(GameRound(gameId = "g1", number = it, game = game, status = GameStatus.PROGRESS)) }
        entityManager.flush()
    }

    private fun recorded(
        round: Int,
        createdDaysAgo: Long,
        endedDaysAgo: Long?,
        purged: Boolean = false,
    ) {
        val id = "g1:$round"

        entityManager.persist(
            GameRecording(
                id = id,
                gameId = "g1",
                roundNumber = round,
                status = if (endedDaysAgo == null) RecordingStatus.RECORDING else RecordingStatus.COMPLETED,
                recordingEndedAt = endedDaysAgo?.let { now.minus(Duration.ofDays(it)) },
            ).apply { if (purged) purgedAt = now.minus(Duration.ofDays(1)) },
        )
        entityManager.flush()
        // The insert stamps created_at itself; the row is back-dated after it.
        entityManager
            .createNativeQuery("update game_recording set created_at = :at where id = :id")
            .setParameter("at", Timestamp.from(now.minus(Duration.ofDays(createdDaysAgo))))
            .setParameter("id", id)
            .executeUpdate()
    }

    private fun candidates(size: Int = 200): List<String> =
        recordings.findPurgeCandidates(cutoff, Date.from(cutoff), PageRequest.of(0, size)).map { it.id }

    @Test
    fun `a recording past the window is read whether it ended or was never heard of again, oldest first`() {
        recorded(1, createdDaysAgo = 32, endedDaysAgo = 31)
        recorded(2, createdDaysAgo = 40, endedDaysAgo = null)
        // Written long ago, ended inside the window: the end is what counts.
        recorded(3, createdDaysAgo = 31, endedDaysAgo = 29)
        recorded(4, createdDaysAgo = 5, endedDaysAgo = null)
        recorded(5, createdDaysAgo = 50, endedDaysAgo = 49, purged = true)
        entityManager.clear()

        assertThat(candidates()).containsExactly("g1:2", "g1:1")
        assertThat(candidates(size = 1)).containsExactly("g1:2")
    }
}
