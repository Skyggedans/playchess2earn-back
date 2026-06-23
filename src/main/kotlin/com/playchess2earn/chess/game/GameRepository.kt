package com.playchess2earn.chess.game

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query


interface GameRepository : JpaRepository<Game, String> {
    fun findAllByStatusIn(status: List<GameStatus>): List<Game>

    @Query(
        """
        select g from Game g
        where g.status in :statuses
        order by (g.lobby.bet + g.lobby.commission) desc, g.updatedAt desc
        """
    )
    fun findTopRunning(statuses: List<GameStatus>, pageable: Pageable): List<Game>

    fun findAllByLobbyCreatorIdAndStatusInOrderByUpdatedAtDesc(
        creatorId: Long, status: List<GameStatus>
    ): List<Game>

    fun findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(
        whitePlayerId: Long, blackPlayerId: Long, status: List<GameStatus>
    ): List<Game>

    @Query(
        """
        select g from Game g
        where (g.lobby.whitePlayer.id = :userId or g.lobby.blackPlayer.id = :userId)
          and g.status in :statuses
        order by g.updatedAt desc
        """
    )
    fun findUserHistory(userId: Long, statuses: List<GameStatus>): List<Game>
}