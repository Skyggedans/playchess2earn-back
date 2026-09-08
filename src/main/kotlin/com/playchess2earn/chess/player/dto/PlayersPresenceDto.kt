package com.playchess2earn.chess.player.dto

import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.player.PlayerPresence

/**
 * A batch of presence changes for the players catalog.
 *
 * A batch rather than a frame per player: the idle sweep turns many rows over at
 * once, and the client applies one patch to the page it is holding.
 *
 * [JsonTypeName] on both — the broadcaster keeps its previous snapshot in Redis,
 * and `RedisMapperRoundtripTest` fails anything that would bake a
 * fully-qualified class name into a stored entry.
 */
@JsonTypeName("PlayersPresenceDto")
data class PlayersPresenceDto(
    val changes: List<PlayerPresenceRowDto>,
)

@JsonTypeName("PlayerPresenceRowDto")
data class PlayerPresenceRowDto(
    val userId: Long,
    val presence: PlayerPresence,
    /** The board to open for a PLAYING row; null for every other presence. */
    val gameId: String? = null,
)
