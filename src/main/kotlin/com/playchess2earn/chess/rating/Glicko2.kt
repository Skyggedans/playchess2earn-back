package com.playchess2earn.chess.rating

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt


/** A player's Glicko-2 state on the original (1500-centred) scale. */
data class Glicko2Rating(
    val rating: Double = Glicko2.DEFAULT_RATING,
    val rd: Double = Glicko2.DEFAULT_RD,
    val volatility: Double = Glicko2.DEFAULT_VOLATILITY,
)

/**
 * Pure Glicko-2 implementation (Glickman, "Example of the Glicko-2 system",
 * glicko.net/glicko/glicko2.pdf). No framework dependencies — fully unit
 * testable. Uses a per-game rating period (a single opponent), which fits the
 * synchronous game-end settlement, with an inactivity RD-inflation pre-step.
 */
object Glicko2 {
    const val SYSTEM_TAU = 0.5
    const val SCALE = 173.7178
    const val DEFAULT_RATING = 1500.0
    const val DEFAULT_RD = 350.0
    const val DEFAULT_VOLATILITY = 0.06

    private const val EPSILON = 1e-6
    private const val MAX_RD = DEFAULT_RD

    /**
     * One-game update for [player] against a single [opponent]. [score] is
     * 1.0 win / 0.5 draw / 0.0 loss from the player's perspective.
     * [elapsedPeriods] inflates the player's RD for inactivity BEFORE the update
     * (`φ ← sqrt(φ² + σ²·t)`). NOT zero-sum — call once per side. Returns the
     * player's new state on the original scale.
     */
    fun update(
        player: Glicko2Rating,
        opponent: Glicko2Rating,
        score: Double,
        elapsedPeriods: Double = 0.0,
    ): Glicko2Rating {
        val mu = (player.rating - DEFAULT_RATING) / SCALE
        val phi0 = player.rd / SCALE
        val sigma = player.volatility

        val muOpponent = (opponent.rating - DEFAULT_RATING) / SCALE
        val phiOpponent = opponent.rd / SCALE

        val phi = if (elapsedPeriods > 0.0) {
            sqrt(phi0 * phi0 + sigma * sigma * elapsedPeriods)
        } else {
            phi0
        }

        val g = gFactor(phiOpponent)
        val e = expectedScore(mu, muOpponent, phiOpponent)

        val v = 1.0 / (g * g * e * (1.0 - e))
        val delta = v * g * (score - e)

        val newSigma = newVolatility(phi, v, delta, sigma)
        val phiStar = sqrt(phi * phi + newSigma * newSigma)
        val newPhi = 1.0 / sqrt(1.0 / (phiStar * phiStar) + 1.0 / v)
        val newMu = mu + newPhi * newPhi * g * (score - e)

        val newRating = SCALE * newMu + DEFAULT_RATING
        val newRd = (SCALE * newPhi).coerceAtMost(MAX_RD)

        return Glicko2Rating(newRating, newRd, newSigma)
    }

    /** Inflate RD for inactivity without playing a game (`φ ← sqrt(φ² + σ²·t)`). */
    fun inflate(player: Glicko2Rating, elapsedPeriods: Double): Glicko2Rating {
        if (elapsedPeriods <= 0.0) {
            return player
        }

        val phi = player.rd / SCALE
        val phiStar = sqrt(phi * phi + player.volatility * player.volatility * elapsedPeriods)

        return player.copy(rd = (SCALE * phiStar).coerceAtMost(MAX_RD))
    }

    private fun gFactor(phi: Double): Double =
        1.0 / sqrt(1.0 + 3.0 * phi * phi / (Math.PI * Math.PI))

    private fun expectedScore(mu: Double, muOpponent: Double, phiOpponent: Double): Double =
        1.0 / (1.0 + exp(-gFactor(phiOpponent) * (mu - muOpponent)))

    /** Solves for the new volatility via the Illinois (regula-falsi) algorithm. */
    private fun newVolatility(phi: Double, v: Double, delta: Double, sigma: Double): Double {
        val a = ln(sigma * sigma)
        val deltaSq = delta * delta
        val phiSq = phi * phi

        fun f(x: Double): Double {
            val ex = exp(x)
            val numerator = ex * (deltaSq - phiSq - v - ex)
            val denominator = 2.0 * (phiSq + v + ex) * (phiSq + v + ex)

            return numerator / denominator - (x - a) / (SYSTEM_TAU * SYSTEM_TAU)
        }

        var lower = a
        var upper = if (deltaSq > phiSq + v) {
            ln(deltaSq - phiSq - v)
        } else {
            var k = 1
            while (f(a - k * SYSTEM_TAU) < 0) {
                k++
            }

            a - k * SYSTEM_TAU
        }

        var fLower = f(lower)
        var fUpper = f(upper)

        while (abs(upper - lower) > EPSILON) {
            val c = lower + (lower - upper) * fLower / (fUpper - fLower)
            val fC = f(c)

            if (fC * fUpper <= 0) {
                lower = upper
                fLower = fUpper
            } else {
                fLower /= 2.0
            }

            upper = c
            fUpper = fC
        }

        return exp(lower / 2.0)
    }
}
