package com.playchess2earn.chess.trophy.dto

import com.playchess2earn.chess.trophy.TrophyCategory
import com.playchess2earn.chess.trophy.TrophyKey
import com.playchess2earn.chess.trophy.TrophyLock
import com.playchess2earn.chess.trophy.TrophyRarity


/**
 * One trophy as the profile's Trophies tab sees it: the rules from the catalog
 * plus this user's progress against them.
 *
 * Carries no name, description or unit — the client owns that copy and keys it
 * off [key], so translations do not need a server-side i18n stack. Nor does it
 * carry the earned XP or tier: those are arithmetic over [tiers]/[xp]/[have],
 * and the client is the only thing that consumes them today.
 *
 * [tiers] and [xp] always hold three entries (bronze, silver, gold). [have] is a
 * Long because Marathon's gold target is 10,000 and lifetime winnings will one
 * day be counted in cents.
 */
data class TrophyDto(
    val key: TrophyKey,
    val category: TrophyCategory,
    val rarity: TrophyRarity,
    val tiers: List<Long>,
    val xp: List<Int>,
    val single: Boolean,
    val have: Long,
    /** Nickname of the opponent faced most; only [TrophyKey.RIVALRY] sets it. */
    val rival: String?,
    /** Null when the trophy is live; otherwise why it cannot be earned. */
    val lock: TrophyLock?,
)
