package com.playchess2earn.chess.service

import com.playchess2earn.chess.dto.stomp.StompGameDto
import com.playchess2earn.chess.entity.Game

interface RunningGamesService {
    fun getRunningGames(userId: Long): List<StompGameDto>
    fun sendRunningGames(userId: Long)
    fun sendRunningGames(userId: Long, runningGames: List<StompGameDto>)
    fun updateCacheForUser(userId: Long, game: Game): List<StompGameDto>
    fun updateCachesAndSend(game: Game)
}