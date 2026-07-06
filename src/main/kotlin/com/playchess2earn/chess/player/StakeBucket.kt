package com.playchess2earn.chess.player

import java.math.BigDecimal


/**
 * A stake band a player is filtered by — "has played a game at this stake". Ranges
 * mirror the design buckets: ⛀5 (≤5), ⛀10 (5–15], ⛀25 (15–40], ⛀50+ (>40).
 * [minExclusive] / [maxInclusive] are null when the band is open on that side.
 */
enum class StakeBucket(val key: String, val minExclusive: BigDecimal?, val maxInclusive: BigDecimal?) {
    S5("5", null, BigDecimal(5)),
    S10("10", BigDecimal(5), BigDecimal(15)),
    S25("25", BigDecimal(15), BigDecimal(40)),
    S50("50", BigDecimal(40), null);

    companion object {
        fun parse(key: String): StakeBucket? = entries.firstOrNull { it.key == key }
    }
}
