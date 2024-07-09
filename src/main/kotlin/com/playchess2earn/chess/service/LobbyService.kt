package com.playchess2earn.chess.service

import com.playchess2earn.chess.dto.*
import com.playchess2earn.chess.entity.User
import org.springframework.data.domain.Pageable

interface LobbyService {
    fun getGames(user: User, pageable: Pageable, filter: LobbyFilterDto): LobbyResponseDto
    fun getGame(id: String): LobbyGameDto
    fun createGame(user: User, createDto: LobbyGameCreateDto): LobbyGameDto
    fun acceptGame(user: User, id: String): LobbyGameDto
    fun setGameCommission(user: User, priorityDto: LobbyCommissionDto): LobbyGameDto
    fun cancelGame(user: User, id: String)
    fun cancelAllChallenges(user: User)
}