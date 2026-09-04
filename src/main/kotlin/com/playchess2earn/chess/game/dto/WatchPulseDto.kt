package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName

/**
 * The platform's live masthead numbers, published beside the live-games
 * snapshot: the Watch hub reads all three, the home page reads two of them.
 *
 * It exists because the snapshot cannot answer either question. That list is
 * capped at thirty boards, so counting it says "30 live boards" on a platform
 * running three hundred; and it carries no viewers of its own.
 *
 * [boards] is honest platform-wide -- it is a count over the same population the
 * snapshot samples from. [watching] is the sum over the published boards only:
 * a global viewer set would be written on every join and so would never idle
 * long enough for its TTL to fire, leaking members from any node that died.
 *
 * [verifiedToday] is how many distinct games the fair-play detector scored since
 * 00:00 UTC. Nullable, and omitted from the frame by `NON_NULL`, so a deployment
 * whose detector has nothing to say sends no key at all rather than a zero the
 * anti-cheat card would print as a fact.
 */
@JsonTypeName("WatchPulseDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class WatchPulseDto(
    @param:JsonProperty("b")
    val boards: Long,
    @param:JsonProperty("w")
    val watching: Int,
    @param:JsonProperty("v")
    val verifiedToday: Long? = null,
)
