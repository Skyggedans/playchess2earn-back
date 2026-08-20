package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapper
import org.mapstruct.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.messaging.simp.user.SimpUserRegistry


@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    injectionStrategy = InjectionStrategy.CONSTRUCTOR,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [UserMapper::class]
)
abstract class LobbyMapper {
    @Autowired
    private val registry: SimpUserRegistry? = null

    abstract fun mapToDto(entity: LobbyGame): LobbyGameDto
    abstract fun mapToStompDto(entity: LobbyGame): StompLobbyGameDto
    abstract fun mapToStompDto(dto: LobbyGameDto): StompLobbyGameDto
    /**
     * The filter a game "belongs to" — intersected against each cached
     * subscriber filter to decide who hears about it.
     *
     * Written by hand, not generated. MapStruct produced an empty
     * `LobbyFilterDto()` and stopped: the DTO is a Kotlin data class whose
     * params all have defaults, so Kotlin emits a no-arg constructor, MapStruct
     * picks it, and `val` properties leave it nothing to write. It compiled,
     * ran, and silently described every game as matching nothing — which made
     * row positions rank over every public game of any status, left the boost
     * tiers with no #1 or #3 to price against, and stopped filtered topics
     * broadcasting at all.
     *
     * `nickname` stays null on purpose: a game has a creator and an accepted
     * player, and which of them a nickname filter means is a question this
     * mapping cannot answer. It was null before too.
     */
    fun mapToFilter(dto: LobbyGameDto): LobbyFilterDto =
        LobbyFilterDto(
            bet = dto.bet,
            time = dto.time,
            timeIncrement = dto.timeIncrement,
            status = dto.status,
            variant = dto.variant,
            recordable = dto.recordable,
        )
    abstract fun mapToDtos(dtos: List<LobbyGame>): List<LobbyGameDto>
    abstract fun mapToEntity(dto: LobbyGameCreateDto): LobbyGame

    @AfterMapping
    fun checkOnlinePlayers(lobby: LobbyGame, @MappingTarget lobbyGameDto: LobbyGameDto): LobbyGameDto {
        val whitePlayerOnline = lobby.whitePlayer?.let {
            registry!!.getUser(it.email)
        } != null

        val blackPlayerOnline = lobby.blackPlayer?.let {
            registry!!.getUser(it.email)
        } != null

        return lobbyGameDto.copy(
            whitePlayerOnline = whitePlayerOnline,
            blackPlayerOnline = blackPlayerOnline,
            creatorOnline = isOnline(lobby.creator),
        )
    }

    /**
     * The entity -> STOMP path skips [checkOnlinePlayers], which only targets
     * [LobbyGameDto]; without this the presence flags would silently go null on
     * every frame built straight from the entity.
     */
    @AfterMapping
    fun checkOnlinePlayers(lobby: LobbyGame, @MappingTarget stompDto: StompLobbyGameDto): StompLobbyGameDto =
        stompDto.copy(
            whitePlayerOnline = lobby.whitePlayer?.let { isOnline(it) } ?: false,
            blackPlayerOnline = lobby.blackPlayer?.let { isOnline(it) } ?: false,
            creatorOnline = isOnline(lobby.creator),
        )

    private fun isOnline(user: User): Boolean = registry!!.getUser(user.email) != null
}