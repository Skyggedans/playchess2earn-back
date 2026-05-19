package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy
import org.springframework.cache.annotation.Cacheable
import java.util.*


@Entity
@Table(name = "games")
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
class Game(
    @Id
    val id: String = "",

    @OneToOne(fetch = FetchType.EAGER, cascade = [CascadeType.MERGE, CascadeType.REMOVE, CascadeType.REFRESH, CascadeType.DETACH])
    @JoinColumn(name = "id")
    @MapsId
    val lobby: LobbyGame,

    @Column
    val fen: String? = null,

    @Column
    val sans: String? = null,

    @Column
    val halfMoves: Int = 0,

    @Column
    val fullMoves: Int = 0,

    @OneToMany(
        mappedBy = "game",
        cascade = [CascadeType.ALL, CascadeType.DETACH],
        fetch = FetchType.EAGER,
        orphanRemoval = true
    )
    val moves: List<GameMove>,

    @Column
    val whitePlayerNickname: String? = null,

    @Column
    val blackPlayerNickname: String? = null,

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

    @OneToOne(
        cascade = [CascadeType.ALL],
        fetch = FetchType.EAGER,
        optional = true,
        orphanRemoval = true
    )
    @JoinColumns(
        JoinColumn(name = "last_move_game_id", referencedColumnName = "game_id"),
        JoinColumn(name = "last_move_number", referencedColumnName = "number")
    )
    val lastMove: GameMove? = null,

    @Column
    val timesPlayed: Int = 0,

    @Column
    val rematchOffered: Boolean? = null
) : AbstractEntity()

fun Game.copy(
    fen: String? = this.fen,
    sans: String? = this.sans,
    halfMoves: Int = this.halfMoves,
    fullMoves: Int = this.fullMoves,
    moves: List<GameMove> = this.moves,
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
    updatedAt: Date? = this.updatedAt,
): Game = Game(
    id = this.id,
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