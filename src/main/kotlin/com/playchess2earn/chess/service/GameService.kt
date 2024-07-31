package com.playchess2earn.chess.service

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.playchess2earn.chess.dto.LobbyGameDto
import com.playchess2earn.chess.dto.stomp.StompGameDto
import com.playchess2earn.chess.dto.stomp.StompGameInteractionDto
import com.playchess2earn.chess.dto.stomp.StompGameMoveDto
import com.playchess2earn.chess.dto.stomp.StompGameShortDto
import com.playchess2earn.chess.entity.Game
import com.playchess2earn.chess.entity.LobbyGame
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.GameSide
import org.springframework.security.core.Authentication

data class GameTimers(
    @JsonProperty("side")
    val side: GameSide,

    @JsonProperty("expiration")
    val expiration: Long,
)

interface GameService {
    fun checkGameTimers(gameId: String)
    fun createGame(lobby: LobbyGame)
    fun getGame(gameId: String): Game
    fun getGameDto(gameId: String): StompGameDto
    fun getGameTimers(gameId: String, side: GameSide, expiration: Long): GameTimers?
    fun getRunningGames(userId: Long): List<StompGameDto>
    fun processInteraction(authentication: Authentication, gameId: String, interaction: StompGameInteractionDto)
    fun move(authentication: Authentication, gameId: String, gameMoveDto: StompGameMoveDto)
    fun rematch(interaction: StompGameInteractionDto, user: User, game: Game): Game
    fun saveGameAndMemoGameDto(game: Game): StompGameDto
    fun sendGameState(gameDto: StompGameShortDto)
    fun sendGameState(gameDto: StompGameDto)
    fun sendGameState(lobbyGameDto: LobbyGameDto)
    fun sendRunningGames(userId: Long)
    fun sendRunningGames(userId: Long, runningGames: List<StompGameDto>)
    fun updateUsersRunningGamesCache(userId: Long, game: Game): List<StompGameDto>
}