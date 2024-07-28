package com.playchess2earn.chess.repository

import com.playchess2earn.chess.dto.LobbyFilterDto
import com.playchess2earn.chess.entity.LobbyGame
import com.playchess2earn.chess.enums.GameType
import com.playchess2earn.chess.enums.LobbyGameStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import org.springframework.data.repository.query.Param

interface LobbyRepository : CrudRepository<LobbyGame, String> {
    @Query(
        value = """
            SELECT pos FROM (SELECT l.*, ROW_NUMBER() OVER (ORDER BY l.commission DESC) AS pos 
            FROM lobbies l WHERE l.status = :status) AS ranked WHERE ranked.id = :lobbyId
        """, nativeQuery = true
    )
    fun findPosition(@Param("lobbyId") lobbyId: String, @Param("status") status: String): Int?

    @Query(
        value = """
            SELECT pos
            FROM (SELECT l.*, ROW_NUMBER() OVER (ORDER BY l.commission DESC) AS pos FROM lobbies l
            WHERE (:#{#filter.status == null} = true OR l.status = :#{#filter.status?.name()})
                AND (:#{#filter.variant == null} = true OR l.variant = :#{#filter.variant?.name()})
                AND (:#{#filter.time == null} = true OR l.time = :#{#filter.time})
                AND (:#{#filter.timeIncrement == null} = true OR l.time_increment = :#{#filter.timeIncrement})
                AND (:#{#filter.bet == null} = true OR l.bet = :#{#filter.bet})
                AND (:#{#filter.recordable == null} = true OR l.recordable = :#{#filter.recordable}))
            AS ranked WHERE ranked.id = :#{#gameId}
        """, nativeQuery = true
    )
    fun findFilterPosition(@Param("filter") filter: LobbyFilterDto, @Param("gameId") gameId: String): Int?

    @Query(
        value = """
            SELECT l
            FROM LobbyGame l
            WHERE (:#{#filter.status == null} = true or l.status = :#{#filter.status})
                AND (:#{#filter.variant == null} = true or l.variant = :#{#filter.variant})
                AND (:#{#filter.time == null} = true or l.time = :#{#filter.time})
                AND (:#{#filter.timeIncrement == null} = true or l.timeIncrement = :#{#filter.timeIncrement})
                AND (:#{#filter.bet == null} = true or l.bet = :#{#filter.bet})
                AND (:#{#filter.recordable == null} = true or l.recordable = :#{#filter.recordable})
                AND (:#{#filter.nickname == null} = true or l.creatorNickname = :#{#filter.nickname} or l.acceptedNickname = :#{#filter.nickname})
            ORDER BY l.commission desc
        """
    )
    fun filter(pageable: Pageable, filter: LobbyFilterDto): Page<LobbyGame>

    fun existsByCreatorNicknameAndNicknameToChallengeAndStatus(
        creatorNickname: String, nicknameToChallenge: String, status: LobbyGameStatus,
    ): Boolean

    fun findByCreatorNicknameAndTypeAndStatus(
        creatorNickname: String, type: GameType, status: LobbyGameStatus,
    ): List<LobbyGame>
}