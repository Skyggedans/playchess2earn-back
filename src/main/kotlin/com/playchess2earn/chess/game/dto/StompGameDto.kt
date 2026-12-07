package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto
import java.math.BigDecimal

@JsonTypeName("StompGameDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class StompGameDto(
    // Short DTO fields
    @param:JsonProperty("id")
    val id: String,
    @param:JsonProperty("f")
    val fen: String? = null,
    /**
     * The position the round started from — on a snapshot only. A board built
     * from the variant alone starts where the variant says (for Chess960, a
     * back rank of its own), so a client joining mid-round could not replay
     * the move list without it. Null on a round from before it was recorded.
     */
    @param:JsonProperty("sf")
    val startFen: String? = null,
    @param:JsonProperty("wt")
    val whitePlayerTime: Int? = null,
    @param:JsonProperty("bt")
    val blackPlayerTime: Int? = null,
    @param:JsonProperty("hm")
    val halfMoves: Int? = null,
    @param:JsonProperty("fm")
    val fullMoves: Int? = null,
    @param:JsonProperty("lm")
    val lastMove: StompGameMoveDto? = null,
    @param:JsonProperty("on")
    val offerNickname: String? = null,
    /**
     * The standing offer's id (EG-478), present exactly while an offer stands.
     * The accept or the decline that answers the offer names it back, and the
     * server refuses one naming another offer: a late copy of an answer to an
     * earlier offer never answers this one.
     */
    @param:JsonProperty("oid")
    val offerId: String? = null,
    @param:JsonProperty("s")
    val status: GameStatus? = null,
    @param:JsonProperty("c")
    val currentSide: GameSide? = null,
    @param:JsonProperty("w")
    val winnerSide: GameSide? = null,
    @param:JsonProperty("rn")
    val currentRoundNumber: Int? = null,
    @param:JsonProperty("ro")
    val rematchOffered: Boolean? = null,
    @param:JsonProperty("ev")
    val evaluation: PositionEvaluationDto? = null,
    // Extended fields
    @param:JsonProperty("wp")
    val whitePlayerNickname: String? = null,
    @param:JsonProperty("bp")
    val blackPlayerNickname: String? = null,
    @param:JsonProperty("ws")
    val whitePlayerScore: Int? = null,
    @param:JsonProperty("bs")
    val blackPlayerScore: Int? = null,
    @param:JsonProperty("m")
    val moves: List<StompGameMoveDto>? = null,
    @param:JsonProperty("tl")
    val timeLimit: GameTimeLimit? = null,
    @param:JsonProperty("l")
    val lobby: StompLobbyGameDto? = null,
    @param:JsonProperty("wrd")
    val whiteRatingDelta: Int? = null,
    @param:JsonProperty("brd")
    val blackRatingDelta: Int? = null,
    // What the finished game settled for — each player's stake, the rake taken
    // off the winner's credit and whether balances actually moved. Null while
    // the game is unfinished and for casual games, which stake nothing.
    @param:JsonProperty("stk")
    val stakeAmount: BigDecimal? = null,
    @param:JsonProperty("rk")
    val rakeAmount: BigDecimal? = null,
    @param:JsonProperty("stl")
    val settled: Boolean? = null,
    /**
     * How long a player may stay disconnected before forfeiting, in seconds.
     * Sent on the frame because a client that has just lost its connection
     * cannot ask for it — it needs the number already in hand to count down.
     * Null when disconnect forfeits are disabled.
     */
    @param:JsonProperty("dg")
    val disconnectGraceSeconds: Long? = null,
    /**
     * The platform's cut of a decisive result, in basis points — the rate, not
     * an amount, so a client can state what a result would be worth before it
     * has happened.
     */
    @param:JsonProperty("rkb")
    val settlementRakeBps: Int? = null,
    /**
     * When the first move now due must be made by, epoch ms (EG-492): white's at
     * the start of a round with a clock, black's once white has moved. Absent
     * once both sides have moved and on a board without a clock. Absolute
     * rather than a remainder because `games_cache` serves this DTO long after
     * it was built; a client counts it down only while fewer than two plies are
     * on the board, never past [firstMoveSeconds], and keeps the last value it
     * was sent (GR-FRAME-06).
     */
    @param:JsonProperty("fmd")
    val firstMoveDueAt: Long? = null,
    /** Each side's window for its first move, in seconds; null when off. */
    @param:JsonProperty("fmw")
    val firstMoveSeconds: Long? = null,
    /**
     * People watching this board right now, guests included -- see
     * [com.playchess2earn.chess.game.GameViewerCountService].
     *
     * Only the live-games snapshot fills it in; on every other producer of this
     * DTO the key is simply absent rather than a zero that would read as "nobody
     * is here".
     */
    @param:JsonProperty("vw")
    val viewers: Int? = null,
    /**
     * Who ended the game by choosing to -- the resigner, or whoever proposed the
     * draw that was accepted -- and which rule ended it.
     *
     * Orthogonal and complementary: [conclusionReason] says what ended the game,
     * [concludedBy] says whose decision it was, and [concludedBy] is null exactly
     * when a rule produced the ending on its own. Together they are what lets the
     * result screen write "You resigned" or "Draw by agreement" instead of
     * re-deriving an ending from the FEN and the winning side. A round voided by
     * a player's absence names that player: a void has no winner to say it.
     */
    @param:JsonProperty("cb")
    val concludedBy: String? = null,
    @param:JsonProperty("cr")
    val conclusionReason: GameConclusionReason? = null,
    /**
     * Whether the white and the black seat are one of the platform's bots
     * (EG-882), so the board, the live feed and the Watch listing can say so
     * without reading the seats' users. Written by `GameMapper` from the
     * seats; false for a human.
     */
    @param:JsonProperty("whiteIsBot")
    val whiteIsBot: Boolean = false,
    @param:JsonProperty("blackIsBot")
    val blackIsBot: Boolean = false,
)
