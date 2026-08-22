package com.playchess2earn.chess.shared.reputation


/**
 * The consequence band a reputation score falls into. Each band is inclusive of
 * its floor ([min]); bands drive product limits (stake caps, withdrawal speed,
 * tournament access) so opponents know who they are playing for money.
 *
 * Lives in `shared` rather than in `reputation`, and deliberately so: `lobby`,
 * `puzzle`, `tournament` and `crypto` all now gate on a band, and four consumers
 * declaring four ports at `reputation` would be four edges pointing at a module
 * whose only job is to be called by them. Same reasoning, and the same home, as
 * [com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort] and
 * [com.playchess2earn.chess.shared.geo.GeoGuard].
 *
 * Serialised by name, so the move changed nothing on the wire.
 */
enum class ReputationBand(val min: Int) {
    EXCELLENT(90),
    GOOD(70),
    WARNING(50),
    RESTRICTED(30),
    SUSPENDED(0);

    /**
     * True when this band is [other] or worse.
     *
     * Bands are declared best-first, so this is an ordinal comparison — spelled
     * out here rather than at each call site, because `ordinal >=` reads as the
     * opposite of what it means.
     */
    fun isAtOrBelow(other: ReputationBand): Boolean = ordinal >= other.ordinal

    companion object {
        /** The band for [score] (the service clamps scores to 0..100). */
        fun of(score: Int): ReputationBand = entries.first { score >= it.min }
    }
}
