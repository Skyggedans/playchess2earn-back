package com.playchess2earn.chess.livekit

/**
 * What a player's identity in a game's room starts with. Spectators get
 * `spectator-…` and the recorder its own, so only a seat token carries it.
 */
private const val PLAYER_IDENTITY_PREFIX = "player-"

/**
 * The identity [LiveKitService.createToken] mints for a player's seat: stable
 * per user, so a reload replaces the stale session instead of leaving a ghost
 * participant, and what the capture rule matches a seat's tracks by.
 */
internal fun playerIdentity(userId: Long): String = "$PLAYER_IDENTITY_PREFIX$userId"

/**
 * The player [identity] belongs to; null for a spectator's, the recorder's or
 * anything else. Only the exact form [playerIdentity] mints reads back.
 */
internal fun playerIdOf(identity: String): Long? =
    identity
        .removePrefix(PLAYER_IDENTITY_PREFIX)
        .toLongOrNull()
        ?.takeIf { playerIdentity(it) == identity }
