package com.playchess2earn.chess.mapper

import com.playchess2earn.chess.dto.LobbyFilterDto
import com.playchess2earn.chess.dto.LobbyGameCreateDto
import com.playchess2earn.chess.dto.LobbyGameDto
import com.playchess2earn.chess.dto.stomp.StompLobbyGameDto
import com.playchess2earn.chess.entity.LobbyGame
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
    abstract fun mapToFilter(dto: LobbyGameDto): LobbyFilterDto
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
        )
    }
}