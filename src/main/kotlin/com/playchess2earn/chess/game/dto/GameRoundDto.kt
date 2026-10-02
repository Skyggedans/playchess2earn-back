package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto

@JsonInclude(JsonInclude.Include.NON_NULL)
data class GameRoundDto(
    @param:JsonProperty("number")
    val number: Int,
    @param:JsonProperty("status")
    val status: GameStatus,
    @param:JsonProperty("fen")
    val fen: String? = null,
    @param:JsonProperty("winnerSide")
    val winnerSide: GameSide? = null,
    /**
     * How this round ended and whose decision it was — the round's own, not the
     * game's current one, which is what the analysis rail used to label every
     * earlier round with. Same pair as on [StompGameDto].
     */
    @param:JsonProperty("conclusionReason")
    val conclusionReason: GameConclusionReason? = null,
    @param:JsonProperty("concludedBy")
    val concludedBy: String? = null,
    /**
     * Who sat white and who sat black in this round (EG-501) — the round's own
     * seats, not the game's current ones: every rematch swaps the colours.
     */
    @param:JsonProperty("whitePlayerNickname")
    val whitePlayerNickname: String? = null,
    @param:JsonProperty("blackPlayerNickname")
    val blackPlayerNickname: String? = null,
    @param:JsonProperty("annulled")
    val annulled: Boolean = false,
    @param:JsonProperty("moves")
    val moves: List<StompGameMoveDto>,
    @param:JsonProperty("recordingStartedAt")
    val recordingStartedAt: Long? = null,
    @param:JsonProperty("evaluation")
    val evaluation: PositionEvaluationDto? = null,
)
