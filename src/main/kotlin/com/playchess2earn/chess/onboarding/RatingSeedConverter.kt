package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.shared.chess.Speed
import kotlin.math.roundToInt

/** One external rating for a speed, with how many games back it (the trust floor). */
data class SpeedRating(
    val rating: Int,
    val games: Int,
)

/** An external per-speed rating snapshot for one platform (nulls = no data). */
data class ExternalRatings(
    val bullet: SpeedRating? = null,
    val blitz: SpeedRating? = null,
    val rapid: SpeedRating? = null,
    val classical: SpeedRating? = null,
)

/** Self-assessment buckets from the onboarding Strength step (mockup `STR_LEVELS`). */
enum class StrengthLevel(
    val startRating: Int,
) {
    NEWCOMER(800),
    CASUAL(1200),
    CLUB(1600),
    TITLED(2100),
}

/**
 * Turns an external (lichess/chess.com) rating snapshot or a self-assessed level
 * into an in-app Glicko-2 seed. External scales run higher than this app's, so a
 * per-platform/per-speed offset is applied, then the value is rounded to the
 * nearest 25 and clamped. A speed is only trusted with at least [MIN_GAMES] games.
 * Pure and deterministic — unit-tested in isolation.
 */
object RatingSeedConverter {
    const val MIN_GAMES = 10
    private const val MIN_SEED = 600
    private const val MAX_SEED = 2600
    private const val STEP = 25

    private val LICHESS_OFFSETS =
        mapOf(
            Speed.BULLET to -40,
            Speed.BLITZ to -50,
            Speed.RAPID to -110,
            Speed.CLASSICAL to -160,
        )

    private val CHESSCOM_OFFSETS =
        mapOf(
            Speed.BULLET to 0,
            Speed.BLITZ to 0,
            Speed.RAPID to -20,
            Speed.CLASSICAL to -40,
        )

    /** A resolved seed: per-speed values (where trusted) plus a single primary/headline. */
    data class Seed(
        val bySpeed: Map<Speed, Int>,
        val primary: Int,
        val primarySpeed: Speed?,
    )

    private fun offsetsFor(platform: LinkedPlatform): Map<Speed, Int> =
        when (platform) {
            LinkedPlatform.LICHESS -> LICHESS_OFFSETS
            LinkedPlatform.CHESSDOTCOM -> CHESSCOM_OFFSETS
        }

    /** Convert one external [rating] for [speed] on [platform] to an in-app seed value. */
    fun convert(
        platform: LinkedPlatform,
        speed: Speed,
        rating: Int,
    ): Int {
        val offset = offsetsFor(platform)[speed] ?: 0
        val rounded = ((rating + offset).toDouble() / STEP).roundToInt() * STEP

        return rounded.coerceIn(MIN_SEED, MAX_SEED)
    }

    /**
     * Resolve a seed from an external snapshot, ignoring speeds below the games
     * floor. The primary is the seed of the most-played trusted speed. Returns
     * null when no speed clears the floor (nothing to seed from — fall back to
     * the self-assessed level, or skip).
     */
    fun fromExternal(
        platform: LinkedPlatform,
        ratings: ExternalRatings,
    ): Seed? {
        val trusted =
            buildMap {
                ratings.bullet?.let { put(Speed.BULLET, it) }
                ratings.blitz?.let { put(Speed.BLITZ, it) }
                ratings.rapid?.let { put(Speed.RAPID, it) }
                ratings.classical?.let { put(Speed.CLASSICAL, it) }
            }.filterValues { it.games >= MIN_GAMES }

        if (trusted.isEmpty()) {
            return null
        }

        val bySpeed = trusted.mapValues { (speed, sr) -> convert(platform, speed, sr.rating) }
        val primarySpeed = trusted.maxByOrNull { it.value.games }!!.key

        return Seed(bySpeed, bySpeed.getValue(primarySpeed), primarySpeed)
    }

    /** A self-assessed level seeds every speed to the same number. */
    fun fromLevel(level: StrengthLevel): Seed = Seed(emptyMap(), level.startRating, null)
}
