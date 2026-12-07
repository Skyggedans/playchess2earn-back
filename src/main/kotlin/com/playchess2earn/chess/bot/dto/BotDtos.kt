package com.playchess2earn.chess.bot.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.bot.BotLevel
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import jakarta.validation.constraints.Min

/**
 * `POST /bot-games` (EG-882): the terms under the matchmaking search's own
 * names and units — [time] and [timeIncrement] in milliseconds, [side] a
 * preference with RANDOM drawn on the server — and the bot's [level].
 */
data class BotGameRequestDto(
    @param:JsonProperty("variant")
    val variant: GameVariant,
    @param:JsonProperty("timeLimit")
    val timeLimit: GameTimeLimit,
    @param:JsonProperty("time")
    @field:Min(0)
    val time: Int,
    @param:JsonProperty("timeIncrement")
    @field:Min(0)
    val timeIncrement: Int,
    @param:JsonProperty("side")
    val side: GameSideSelection = GameSideSelection.RANDOM,
    @param:JsonProperty("level")
    val level: BotLevel,
)

/** The game the bot game was opened as; the client navigates to it. */
data class BotGameCreatedDto(
    @param:JsonProperty("gameId")
    val gameId: String,
)
