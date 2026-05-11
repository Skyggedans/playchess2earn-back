package com.playchess2earn.chess.service

import com.playchess2earn.chess.entity.Game
import livekit.LivekitModels.Room
import org.springframework.security.core.Authentication

interface LiveKitService {
    fun createToken(authentication: Authentication?, gameId: String): String
    fun createRoomForGame(game: Game): Room
    fun deleteGameRoom(gameId: String)
}