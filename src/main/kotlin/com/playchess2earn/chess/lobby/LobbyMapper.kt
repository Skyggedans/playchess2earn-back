package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.lobby.dto.LobbyRatingDto
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapper
import com.playchess2earn.chess.user.dto.UserPresenceDto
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

    /**
     * Last-seen stamps for the creator seat.
     *
     * Set rather than field-injected, unlike [registry]: `ModularityTests`
     * rejects field injection of a type belonging to another module, and this
     * abstract class cannot take a constructor because MapStruct generates the
     * implementation's. Nullable so a mapper built by hand in a test reports no
     * stamp rather than throwing — which is exactly what the row did before.
     */
    private var presence: OnlinePresenceService? = null

    @Autowired
    fun setPresence(presence: OnlinePresenceService) {
        this.presence = presence
    }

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
            // Derived, not carried: a game has no speed column. It must be set
            // here all the same — a cached subscriber filter naming a speed is
            // intersected against this, and leaving it null would quietly stop
            // every speed-filtered topic from ever broadcasting.
            speed = SpeedClassifier.classify(dto.timeLimit, dto.time, dto.timeIncrement),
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

        val creatorOnline = isOnline(lobby.creator)

        return lobbyGameDto.copy(
            // Folded in here rather than given its own @AfterMapping: MapStruct
            // returns from the FIRST after-mapping method that returns a value,
            // so a second one is generated and never called.
            rating = LobbyRatingDto.of(lobby.isRated),
            whitePlayerOnline = whitePlayerOnline,
            blackPlayerOnline = blackPlayerOnline,
            creatorOnline = creatorOnline,
            creator = lobbyGameDto.creator.copy(
                title = playerTitleLabel(lobbyGameDto.creator.title, lobbyGameDto.creator.rating),
                presence = UserPresenceDto(online = creatorOnline, lastSeenAt = lastSeenOf(lobby.creator, creatorOnline)),
            ),
        )
    }

    /**
     * The entity -> STOMP path skips [checkOnlinePlayers], which only targets
     * [LobbyGameDto]; without this the presence flags would silently go null on
     * every frame built straight from the entity.
     */
    @AfterMapping
    fun checkOnlinePlayers(lobby: LobbyGame, @MappingTarget stompDto: StompLobbyGameDto): StompLobbyGameDto {
        val creatorOnline = isOnline(lobby.creator)

        return stompDto.copy(
            rating = LobbyRatingDto.of(lobby.isRated),
            whitePlayerOnline = lobby.whitePlayer?.let { isOnline(it) } ?: false,
            blackPlayerOnline = lobby.blackPlayer?.let { isOnline(it) } ?: false,
            creatorOnline = creatorOnline,
            creator = stompDto.creator?.let {
                it.copy(
                    title = playerTitleLabel(it.title, it.rating),
                    lastSeenAt = lastSeenOf(lobby.creator, creatorOnline),
                )
            },
        )
    }

    /**
     * The DTO -> STOMP path has no entity to ask, so it carries across what the
     * REST row already worked out. Without it a realtime frame would drop the
     * stamp the page it is updating is currently showing.
     */
    @AfterMapping
    fun carryCreatorPresence(dto: LobbyGameDto, @MappingTarget stompDto: StompLobbyGameDto): StompLobbyGameDto =
        stompDto.copy(
            rating = dto.rating,
            creator = stompDto.creator?.copy(lastSeenAt = dto.creator.presence?.lastSeenAt),
        )

    private fun isOnline(user: User): Boolean = registry!!.getUser(user.email) != null

    /**
     * When [user] was last at the board, or null while they are there now.
     *
     * Published for the creator seat only. That seat already carries an
     * ungated `creatorOnline` on every public row -- it is a game they chose to
     * advertise -- and this is the same fact with a number on it, shown only
     * while they are away. Seated players are not enriched. If product ever
     * wants it gated, `UserOnlineVisibilityProvider` wraps this one call.
     */
    private fun lastSeenOf(user: User, isOnline: Boolean): Long? {
        if (isOnline) {
            return null
        }

        return user.id?.let { presence?.lastSeenAt(it)?.toEpochMilli() }
    }
}