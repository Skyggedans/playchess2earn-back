package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.Date

/**
 * One game the arena created between two registered players.
 *
 * [gameId] is the id of the real `Game` (and of the `LobbyGame` it shares a
 * primary key with), stored as a plain string with **no** foreign key: `game`
 * must not gain a dependency on `tournament`, and the unique index on it is what
 * stops two nodes recording the same pairing twice.
 *
 * The players are plain user ids rather than associations. This table is written
 * on every pairing and read by the pairing tick, which needs ids and nothing
 * else; the standings join through [TournamentPlayer] for anything a human sees.
 *
 * [whitePoints]/[blackPoints] and [whiteOnFire]/[blackOnFire] record what the
 * game actually scored and whether the streak multiplier applied, so the
 * per-game score chips in the standings are replayed from server truth rather
 * than recomputed by the client.
 */
@Entity
@Table(name = "tournament_pairings")
class TournamentPairing(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tournament_id", referencedColumnName = "id", nullable = false)
    val tournament: Tournament,
    @Column(name = "game_id", nullable = false, unique = true, length = 16)
    val gameId: String,
    /** Monotonic index of this pairing within the tournament — the arena's ordering. */
    @Column(nullable = false)
    val sequence: Int,
    /** Lowest free board number at pairing time; released back when the game ends. */
    @Column(name = "board_number", nullable = false)
    val boardNumber: Int,
    @Column(name = "white_user_id", nullable = false)
    val whiteUserId: Long,
    @Column(name = "black_user_id", nullable = false)
    val blackUserId: Long,
    @Column(name = "white_points", nullable = false)
    val whitePoints: Int = 0,
    @Column(name = "black_points", nullable = false)
    val blackPoints: Int = 0,
    @Column(name = "white_on_fire", nullable = false)
    val whiteOnFire: Boolean = false,
    @Column(name = "black_on_fire", nullable = false)
    val blackOnFire: Boolean = false,
    @Column(name = "winner_user_id")
    val winnerUserId: Long? = null,
    @Column
    @Enumerated(EnumType.STRING)
    val result: TournamentPairingResult? = null,
    @Column(name = "started_at", nullable = false)
    val startedAt: Instant = Instant.now(),
    /** Set exactly once, by the scoring path — the idempotency marker for a result. */
    @Column(name = "finished_at")
    val finishedAt: Instant? = null,
) : AbstractEntity() {
    /** The other side's user id, or null if [userId] did not play this pairing. */
    fun opponentOf(userId: Long): Long? =
        when (userId) {
            whiteUserId -> blackUserId
            blackUserId -> whiteUserId
            else -> null
        }
}

fun TournamentPairing.copy(
    whitePoints: Int = this.whitePoints,
    blackPoints: Int = this.blackPoints,
    whiteOnFire: Boolean = this.whiteOnFire,
    blackOnFire: Boolean = this.blackOnFire,
    winnerUserId: Long? = this.winnerUserId,
    result: TournamentPairingResult? = this.result,
    finishedAt: Instant? = this.finishedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): TournamentPairing =
    TournamentPairing(
        id = this.id,
        tournament = this.tournament,
        gameId = this.gameId,
        sequence = this.sequence,
        boardNumber = this.boardNumber,
        whiteUserId = this.whiteUserId,
        blackUserId = this.blackUserId,
        whitePoints = whitePoints,
        blackPoints = blackPoints,
        whiteOnFire = whiteOnFire,
        blackOnFire = blackOnFire,
        winnerUserId = winnerUserId,
        result = result,
        startedAt = this.startedAt,
        finishedAt = finishedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
