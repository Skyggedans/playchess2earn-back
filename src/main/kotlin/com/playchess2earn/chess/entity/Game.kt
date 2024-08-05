package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.GameSide
import com.playchess2earn.chess.enums.GameStatus
import com.playchess2earn.chess.enums.GameTimeLimit
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy
import java.util.*

@Entity
@Table(name = "games")
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
class Game(
    @Id
    var id: String? = null,

    @Column
    val whitePlayerNickname: String? = null,

    @Column
    val blackPlayerNickname: String? = null,

    @Column
    @OneToMany(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER)
    val moves: List<GameMove>,

    @Column
    val fen: String? = null,

    @Column
    val sans: String? = null,

    @Column
    val halfMoves: Int = 0,

    @Column
    val fullMoves: Int = 0,

    @Column
    val whitePlayerTime: Int = 0,

    @Column
    val whitePlayerScore: Int = 0,

    @Column
    val blackPlayerTime: Int = 0,

    @Column
    val blackPlayerScore: Int = 0,

    @Column
    @Enumerated(EnumType.STRING)
    val timeLimit: GameTimeLimit,

    @Column
    @Enumerated(EnumType.STRING)
    val status: GameStatus,

    @Column
    val offerNickname: String? = null,

    @Column
    @Enumerated(EnumType.STRING)
    val currentSide: GameSide? = null,

    @Column
    @Enumerated(EnumType.STRING)
    val winnerSide: GameSide? = null,

    @OneToOne(fetch = FetchType.EAGER)
    @MapsId
    val lobby: LobbyGame,

    @OneToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "last_move_id", referencedColumnName = "id", nullable = true)
    val lastMove: GameMove? = null,

    @Column
    val timesPlayed: Int = 0,

    @Column
    val rematchOffered: Boolean? = null,
) : AbstractEntity()

fun Game.copy(
    id: String? = this.id,
    moves: List<GameMove> = this.moves,
    fen: String? = this.fen,
    sans: String? = this.sans,
    halfMoves: Int = this.halfMoves,
    fullMoves: Int = this.fullMoves,
    whitePlayerNickname: String? = this.whitePlayerNickname,
    whitePlayerTime: Int = this.whitePlayerTime,
    whitePlayerScore: Int = this.whitePlayerScore,
    blackPlayerNickname: String? = this.blackPlayerNickname,
    blackPlayerTime: Int = this.blackPlayerTime,
    blackPlayerScore: Int = this.blackPlayerScore,
    timeLimit: GameTimeLimit = this.timeLimit,
    status: GameStatus = this.status,
    offerNickname: String? = this.offerNickname,
    currentSide: GameSide? = this.currentSide,
    winnerSide: GameSide? = this.winnerSide,
    lobby: LobbyGame = this.lobby,
    lastMove: GameMove? = this.lastMove,
    timesPlayed: Int = this.timesPlayed,
    rematchOffered: Boolean? = this.rematchOffered,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt
): Game = Game(
    id = id,
    moves = moves,
    fen = fen,
    sans = sans,
    halfMoves = halfMoves,
    fullMoves = fullMoves,
    whitePlayerNickname = whitePlayerNickname,
    whitePlayerTime = whitePlayerTime,
    whitePlayerScore = whitePlayerScore,
    blackPlayerNickname = blackPlayerNickname,
    blackPlayerTime = blackPlayerTime,
    blackPlayerScore = blackPlayerScore,
    timeLimit = timeLimit,
    status = status,
    offerNickname = offerNickname,
    currentSide = currentSide,
    winnerSide = winnerSide,
    lobby = lobby,
    lastMove = lastMove,
    timesPlayed = timesPlayed,
    rematchOffered = rematchOffered
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}