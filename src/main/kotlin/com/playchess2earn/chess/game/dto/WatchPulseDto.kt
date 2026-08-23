package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName

/**
 * The Watch hub's masthead numbers, published beside the live-games snapshot.
 *
 * It exists because the snapshot cannot answer either question. That list is
 * capped at thirty boards, so counting it says "30 live boards" on a platform
 * running three hundred; and it carries no viewers of its own.
 *
 * [boards] is honest platform-wide -- it is a count over the same population the
 * snapshot samples from. [watching] is the sum over the published boards only:
 * a global viewer set would be written on every join and so would never idle
 * long enough for its TTL to fire, leaking members from any node that died.
 */
@JsonTypeName("WatchPulseDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class WatchPulseDto(
    @param:JsonProperty("b")
    val boards: Long,
    @param:JsonProperty("w")
    val watching: Int,
)
