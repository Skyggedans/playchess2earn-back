package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.JpaRepository


interface GameRepository : JpaRepository<Game, String> {
    fun findAllByStatusIn(status: List<GameStatus>): List<Game>

    fun findAllByLobbyCreatorIdAndStatusInOrderByUpdatedAtDesc(
        creatorId: Long, status: List<GameStatus>
    ): List<Game>

    fun findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(
        whitePlayerId: Long, blackPlayerId: Long, status: List<GameStatus>
    ): List<Game>
}