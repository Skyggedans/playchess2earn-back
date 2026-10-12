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


@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    injectionStrategy = InjectionStrategy.CONSTRUCTOR,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [UserMapper::class]
)
abstract class LobbyMapper {
    /**
     * Who is connected, and when the absent were last seen.
     *
     * Read from Redis, which every replica shares (EG-511). The flags used to
     * come from Spring's `SimpUserRegistry`, which knows only the sessions of
     * its own JVM: with two replicas, a list served by the one that did not
     * hold the creator's socket showed a connected creator offline.
     *
     * Set rather than field-injected: `ModularityTests` rejects field
     * injection of a type belonging to another module, and this abstract
     * class cannot take a constructor because MapStruct generates the
     * implementation's. Nullable so a mapper built by hand in a test reads
     * everyone as offline, with no stamp, rather than throwing.
     */
    private var presence: OnlinePresenceService? = null

    @Autowired
    fun setPresence(presence: OnlinePresenceService) {
        this.presence = presence
    }

    /** One board's row, its seats read for it alone. A page reads them once for all its boards: [seatsOf]. */
    fun mapToDto(entity: LobbyGame): LobbyGameDto = mapToDto(entity, seatsOf(listOf(entity)))

    abstract fun mapToDto(
        entity: LobbyGame,
        @Context seats: LobbySeats,
    ): LobbyGameDto

    /** One board's frame, its seats read for it alone. */
    fun mapToStompDto(entity: LobbyGame): StompLobbyGameDto = mapToStompDto(entity, seatsOf(listOf(entity)))

    abstract fun mapToStompDto(
        entity: LobbyGame,
        @Context seats: LobbySeats,
    ): StompLobbyGameDto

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

    /** A page of rows, their seats read once for the whole page. */
    fun mapToDtos(games: List<LobbyGame>): List<LobbyGameDto> {
        val seats = seatsOf(games)

        return games.map { mapToDto(it, seats) }
    }

    abstract fun mapToEntity(dto: LobbyGameCreateDto): LobbyGame

    /**
     * Who of [games]' players is connected, in one Redis call, and when their
     * absent creators were last seen, in one query: a page costs the same two
     * lookups whatever its length.
     */
    fun seatsOf(games: Collection<LobbyGame>): LobbySeats {
        val presence = presence ?: return LobbySeats.NOBODY
        val players = games.flatMap { listOfNotNull(it.creator.id, it.whitePlayer?.id, it.blackPlayer?.id) }.toSet()

        if (players.isEmpty()) {
            return LobbySeats.NOBODY
        }

        val online = presence.areOnline(players)
        // Published for the creator seat only; see [LobbySeats.lastSeenOf].
        val away = games.mapNotNull { it.creator.id }.filterNot { it in online }.toSet()

        return LobbySeats(online, presence.lastSeenAt(away))
    }

    @AfterMapping
    fun checkOnlinePlayers(
        lobby: LobbyGame,
        @MappingTarget lobbyGameDto: LobbyGameDto,
        @Context seats: LobbySeats,
    ): LobbyGameDto {
        val whitePlayerOnline = seats.isOnline(lobby.whitePlayer)
        val blackPlayerOnline = seats.isOnline(lobby.blackPlayer)
        val creatorOnline = seats.isOnline(lobby.creator)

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
                presence = UserPresenceDto(online = creatorOnline, lastSeenAt = seats.lastSeenOf(lobby.creator)),
            ),
        )
    }

    /**
     * The entity -> STOMP path skips [checkOnlinePlayers], which only targets
     * [LobbyGameDto]; without this the presence flags would silently go null on
     * every frame built straight from the entity.
     */
    @AfterMapping
    fun checkOnlinePlayers(
        lobby: LobbyGame,
        @MappingTarget stompDto: StompLobbyGameDto,
        @Context seats: LobbySeats,
    ): StompLobbyGameDto =
        stompDto.copy(
            rating = LobbyRatingDto.of(lobby.isRated),
            whitePlayerOnline = seats.isOnline(lobby.whitePlayer),
            blackPlayerOnline = seats.isOnline(lobby.blackPlayer),
            creatorOnline = seats.isOnline(lobby.creator),
            creator = stompDto.creator?.let {
                it.copy(
                    title = playerTitleLabel(it.title, it.rating),
                    lastSeenAt = seats.lastSeenOf(lobby.creator),
                )
            },
        )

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
}
