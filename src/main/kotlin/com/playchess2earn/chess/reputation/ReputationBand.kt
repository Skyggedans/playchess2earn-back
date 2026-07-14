package com.playchess2earn.chess.reputation


/**
 * The consequence band a reputation score falls into. Each band is inclusive of
 * its floor ([min]); bands drive product limits (fees, withdrawal speed, stake
 * access) so opponents know who they are playing for money.
 */
enum class ReputationBand(val min: Int) {
    EXCELLENT(90),
    GOOD(70),
    WARNING(50),
    RESTRICTED(30),
    SUSPENDED(0);

    companion object {
        /** The band for [score] (the service clamps scores to 0..100). */
        fun of(score: Int): ReputationBand = entries.first { score >= it.min }
    }
}
