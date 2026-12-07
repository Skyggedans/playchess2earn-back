package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.isBot
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.MapsId
import jakarta.persistence.OneToMany
import jakarta.persistence.OneToOne
import jakarta.persistence.OrderBy
import jakarta.persistence.Table
import jakarta.persistence.Transient
import jakarta.persistence.Version
import java.math.BigDecimal
import java.util.Date

/**
 * A game as one immutable snapshot: every change is a [copy] merged back whole
 * by `GameService.saveGame`, guarded by [version].
 *
 * Deliberately outside Hibernate's second-level cache. That cache is per JVM
 * (Ehcache, on-heap), production runs two replicas, and a client sticks to one
 * of them -- so the two players of one game routinely write from different
 * nodes, and a node's cached copy is stale the moment the other one commits.
 * Reads that need to be fast come from the Redis `games_cache` DTO; a command
 * pays one primary-key select for a row it can trust.
 */
@Entity
@Table(name = "games")
class Game(
    @Id
    val id: String = "",
    @OneToOne(fetch = FetchType.EAGER, cascade = [CascadeType.MERGE, CascadeType.REMOVE, CascadeType.REFRESH, CascadeType.DETACH])
    @JoinColumn(name = "id")
    @MapsId
    val lobby: LobbyGame,
    @Column
    val fen: String? = null,
    // The whole SAN list, written again on every move and read back to rebuild
    // the board. text: the varchar(255) an unqualified String gets ran out
    // around move 30, and the next move could not be saved (EG-500).
    @Column(columnDefinition = "text")
    val sans: String? = null,
    @Column
    val halfMoves: Int = 0,
    @Column
    val fullMoves: Int = 0,
    // In ply order, said in the query: without it the rows come back in the
    // order they lie on disk, and a move lands on whichever page the inserting
    // connection's backend holds -- with two replicas taking turns ply by ply,
    // ply 2 can lie before ply 1. Whatever reads the list by position (a
    // takeback's "last kept ply", a snapshot's `m`) then reads the wrong ply
    // (EG-539).
    @OneToMany(
        mappedBy = "game",
        cascade = [CascadeType.ALL, CascadeType.DETACH],
        fetch = FetchType.EAGER,
        orphanRemoval = true,
    )
    @OrderBy("roundNumber ASC, number ASC")
    val allMoves: List<GameMove>,
    @Column
    val whitePlayerNickname: String? = null,
    @Column
    val blackPlayerNickname: String? = null,
    @Column
    val whitePlayerTime: Int = 0,
    /**
     * The series score: the wins of whoever sits white, and black, now --
     * `SeriesScore` over the rounds (EG-445), which are the record. Written only
     * by [GameRepository.recountSeriesScore], from the rounds, by the save that
     * decides a round or opens one and by a fair-play verdict or its overturn,
     * each holding the row. Not updatable through the entity (EG-549): every
     * command copies the game it read and merges the copy back whole, and the
     * recount leaves the version alone, so a command that read the game before
     * a verdict committed wrote the score it had read back over the recount. A
     * copy still carries what it read; the frame takes the row's.
     */
    @Column(updatable = false)
    val whitePlayerScore: Int = 0,
    @Column
    val blackPlayerTime: Int = 0,
    /** Black's half of the series score; see [whitePlayerScore]. */
    @Column(updatable = false)
    val blackPlayerScore: Int = 0,
    @Column
    @Enumerated(EnumType.STRING)
    val timeLimit: GameTimeLimit,
    @Column
    @Enumerated(EnumType.STRING)
    val status: GameStatus,
    @Column
    val offerNickname: String? = null,
    /**
     * The standing offer's id (EG-478): minted by every OFFER -- a draw, a
     * takeback, a rematch -- framed as `oid`, and named back by the accept or
     * the decline that answers it, so a late copy of an answer to an earlier
     * offer is told from an answer to this one. Null whenever no offer stands:
     * `GameService.saveGame` keeps it so, whichever change took the offer away.
     */
    @Column(name = "offer_id")
    val offerId: String? = null,
    @Column
    @Enumerated(EnumType.STRING)
    val currentSide: GameSide? = null,
    @Column
    @Enumerated(EnumType.STRING)
    val winnerSide: GameSide? = null,
    /**
     * The live evaluation of the board, written only by its targeted updates:
     * the analysis listener's ([GameRepository.updateEvaluation]) and the
     * rematch's clear ([GameRepository.clearEvaluation]). Not updatable
     * through the entity (EG-548): every command copies the game it read and
     * merges the copy back whole, and the listener's update leaves the
     * version alone, so a move, a resignation or any other command that read
     * the game before the last ply's evaluation committed wrote the one it
     * had read back over it. A copy still carries what it read, to its frame.
     */
    @Column(name = "evaluation_cp", updatable = false)
    val evaluationCp: Int? = null,
    @Column(name = "evaluation_mate", updatable = false)
    val evaluationMate: Int? = null,
    @Column(name = "evaluation_depth", updatable = false)
    val evaluationDepth: Int? = null,
    @Column(name = "evaluation_best_move", updatable = false)
    val evaluationBestMove: String? = null,
    @Column(name = "evaluation_engine", updatable = false)
    val evaluationEngine: String? = null,
    @Column
    val rematchOffered: Boolean? = null,
    @Column(nullable = false)
    val currentRoundNumber: Int = 1,
    @Column(name = "white_rating_delta")
    val whiteRatingDelta: Int? = null,
    @Column(name = "black_rating_delta")
    val blackRatingDelta: Int? = null,
    /**
     * Total engaged play time across all rounds, in milliseconds — the sum of
     * per-move elapsed deltas, each capped (see [GameDuration]) so idle time in
     * unlimited/correspondence games doesn't inflate it. Set once the game
     * reaches a terminal status (see `GameService.saveGame`); null while the
     * game is unfinished or awaiting backfill.
     */
    @Column(name = "duration_ms")
    val durationMs: Long? = null,
    /**
     * Who ended the game by choosing to: the resigner, or the player who
     * proposed the draw that was then accepted.
     *
     * Null for every other ending — checkmate, timeout, forfeit, and crucially a
     * draw that arrived by stalemate, threefold or the fifty-move rule. That
     * distinction is the whole point: a `DRAW` row was previously
     * indistinguishable from an agreed one, because `offerNickname` is nulled in
     * place by the accept with no audit row and no system message to recover it
     * from afterwards.
     *
     * One more case: a round voided by a player's absence -- a first move never
     * made, a player gone before the first moves (EG-492) -- names that player.
     * A void has no winner, so nothing else on the row says whose it was.
     */
    @Column(name = "concluded_by")
    val concludedBy: String? = null,
    /**
     * How the game ended, as a rule rather than as a status — see
     * [GameConclusionReason].
     *
     * Orthogonal to [concludedBy], which names who chose it: this says which
     * rule ended the game, that says whose decision it was, and the two together
     * are what the result screen needs to stop guessing from the FEN.
     */
    @Column(name = "conclusion_reason")
    @Enumerated(EnumType.STRING)
    val conclusionReason: GameConclusionReason? = null,
    /**
     * What the game settled for, captured when the result was decided (see
     * `GameService.settleRating`): each player's stake, the rake taken off the
     * winner's credit, and whether the money ledger actually moved
     * (`money.enforce`). Persisted rather than recomputed so the result screen
     * keeps showing the arithmetic the game was settled with, even after the
     * configured rake changes. All null for casual games — nothing is staked.
     */
    @Column(name = "stake_amount")
    val stakeAmount: BigDecimal? = null,
    @Column(name = "rake_amount")
    val rakeAmount: BigDecimal? = null,
    @Column(name = "settled")
    val settled: Boolean? = null,
    /**
     * When [settled] was decided.
     *
     * Separate from `updatedAt`, which moves whenever anything writes the row
     * again -- a stale-game sweep, a rematch offer being cleared -- and so
     * cannot bound "today's winnings" or "the last 24 hours" without letting
     * older games drift into them.
     */
    @Column(name = "settled_at")
    val settledAt: Date? = null,
    /**
     * When the first move now due must have been made by (EG-492): white's at
     * the start of a round, black's once white has moved. Null once both sides
     * have moved, on a board without a clock, and on a finished one --
     * `GameService.saveGame` keeps it so, and indexes it for the sweep that
     * voids a round whose first move never came.
     */
    @Column(name = "first_move_deadline")
    val firstMoveDeadline: Date? = null,
    /**
     * Optimistic lock, bumped by Hibernate on every UPDATE of this row and
     * checked on the way back in. A copy taken from a snapshot the database has
     * moved past is refused (`OptimisticLockException`) instead of overwriting
     * the newer columns -- the 44b8ce3 shape, and the stale copy the other
     * replica would otherwise merge back. Carried by [copy], never set by hand.
     * Default 0 rather than null: Hibernate classifies a null version as
     * transient and would INSERT the copy (duplicate key).
     */
    @Version
    @Column(nullable = false)
    val version: Long = 0,
) : AbstractEntity() {
    @get:Transient
    val moves: List<GameMove>
        get() = allMoves.filter { it.roundNumber == currentRoundNumber }

    @get:Transient
    val lastMove: GameMove?
        get() = moves.maxByOrNull { it.number }
}

fun Game.copy(
    fen: String? = this.fen,
    sans: String? = this.sans,
    halfMoves: Int = this.halfMoves,
    fullMoves: Int = this.fullMoves,
    allMoves: List<GameMove> = this.allMoves,
    whitePlayerNickname: String? = this.whitePlayerNickname,
    whitePlayerTime: Int = this.whitePlayerTime,
    whitePlayerScore: Int = this.whitePlayerScore,
    blackPlayerNickname: String? = this.blackPlayerNickname,
    blackPlayerTime: Int = this.blackPlayerTime,
    blackPlayerScore: Int = this.blackPlayerScore,
    timeLimit: GameTimeLimit = this.timeLimit,
    status: GameStatus = this.status,
    offerNickname: String? = this.offerNickname,
    offerId: String? = this.offerId,
    currentSide: GameSide? = this.currentSide,
    winnerSide: GameSide? = this.winnerSide,
    evaluationCp: Int? = this.evaluationCp,
    evaluationMate: Int? = this.evaluationMate,
    evaluationDepth: Int? = this.evaluationDepth,
    evaluationBestMove: String? = this.evaluationBestMove,
    evaluationEngine: String? = this.evaluationEngine,
    lobby: LobbyGame = this.lobby,
    rematchOffered: Boolean? = this.rematchOffered,
    currentRoundNumber: Int = this.currentRoundNumber,
    whiteRatingDelta: Int? = this.whiteRatingDelta,
    blackRatingDelta: Int? = this.blackRatingDelta,
    durationMs: Long? = this.durationMs,
    concludedBy: String? = this.concludedBy,
    conclusionReason: GameConclusionReason? = this.conclusionReason,
    stakeAmount: BigDecimal? = this.stakeAmount,
    rakeAmount: BigDecimal? = this.rakeAmount,
    settled: Boolean? = this.settled,
    settledAt: Date? = this.settledAt,
    firstMoveDeadline: Date? = this.firstMoveDeadline,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): Game =
    Game(
        id = this.id,
        allMoves = allMoves,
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
        offerId = offerId,
        currentSide = currentSide,
        winnerSide = winnerSide,
        evaluationCp = evaluationCp,
        evaluationMate = evaluationMate,
        evaluationDepth = evaluationDepth,
        evaluationBestMove = evaluationBestMove,
        evaluationEngine = evaluationEngine,
        lobby = lobby,
        rematchOffered = rematchOffered,
        currentRoundNumber = currentRoundNumber,
        whiteRatingDelta = whiteRatingDelta,
        blackRatingDelta = blackRatingDelta,
        durationMs = durationMs,
        concludedBy = concludedBy,
        conclusionReason = conclusionReason,
        stakeAmount = stakeAmount,
        rakeAmount = rakeAmount,
        settled = settled,
        settledAt = settledAt,
        firstMoveDeadline = firstMoveDeadline,
        version = this.version,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }

/** Whether a seat is one of the platform's bots (EG-882): free, unrated, and counted for nothing. */
val Game.hasBot: Boolean
    get() = lobby.whitePlayer?.isBot == true || lobby.blackPlayer?.isBot == true
