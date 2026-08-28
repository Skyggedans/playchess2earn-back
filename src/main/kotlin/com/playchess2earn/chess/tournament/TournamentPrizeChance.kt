package com.playchess2earn.chess.tournament

import java.time.Duration
import java.time.Instant

/**
 * A player's odds of finishing in the money, as an estimate.
 *
 * The design draws a percentage ring here and never says what the percentage
 * means, so this file is where the product decision lives. It is deliberately
 * the simplest model that cannot lie in an obvious direction, and it is a first
 * version — the shape below is meant to be argued with, not treated as settled.
 *
 * **The model.** How many points can still realistically be won, and is the gap
 * to the prize zone smaller than that?
 *
 *  1. Time left is `endsAt - now`.
 *  2. A player's own pace is the elapsed arena time divided by the games they
 *     have actually finished. That folds in the wait between pairings, which a
 *     figure derived from the time control would miss — an arena spends real
 *     minutes with players sitting in the pool. With no games yet, fall back to
 *     the time control's own expectation.
 *  3. Games left is time left divided by that pace.
 *  4. Winnable points is games left times [TournamentScoring.WIN_POINTS], at the
 *     undoubled rate. A double-point streak is upside, not the base case, and
 *     an estimate that assumed it would flatter everyone equally.
 *  5. Below the zone: the chance falls linearly from 1 to 0 as the gap grows
 *     towards everything still winnable. Needing more than can be won is 0.
 *  6. Inside the zone: the same line, measured on the cushion over the first
 *     player outside it. A big cushion late is near-certain; a one-point
 *     cushion with an hour left is not.
 *
 * **What it knowingly ignores.** Every rival is also playing, so the cut-off
 * moves too — the gap is treated as static, which flatters a chaser and
 * understates a leader. Ties at the cut-off are broken on tournament
 * performance ([TournamentScoring.performanceDelta]), not points, so two
 * players level on points do not have equal odds. And it says nothing about how
 * strong anyone is.
 *
 * Pure by design, like [TournamentPrizes] and [TournamentScoring]: no
 * repositories, no clock of its own, every input passed in. That is what makes
 * the model arguable — you can read it, and you can test it.
 */
object TournamentPrizeChance {
    /** Below this many games left there is not enough runway to model anything. */
    private const val MIN_GAMES = 1

    /**
     * The estimate as a percentage, or null when there is nothing to estimate —
     * the event pays nothing, has not started, or is over.
     *
     * [pointsToPrizeZone] is the gap the standings already compute; null means
     * the viewer is inside the zone, and [cushion] then says by how much.
     */
    fun estimate(
        now: Instant,
        startedAt: Instant?,
        endsAt: Instant,
        gamesPlayed: Int,
        timeBaseMs: Int,
        timeIncrementMs: Int,
        pointsToPrizeZone: Int?,
        cushion: Int?,
    ): Int? {
        val startedAt = startedAt ?: return null

        if (!now.isBefore(endsAt)) return null

        val remaining = Duration.between(now, endsAt)
        val elapsed = Duration.between(startedAt, now)

        val paceMinutes =
            if (gamesPlayed > 0 && !elapsed.isNegative && !elapsed.isZero) {
                elapsed.toMillis().toDouble() / gamesPlayed / MILLIS_PER_MINUTE
            } else {
                expectedGameMinutes(timeBaseMs, timeIncrementMs)
            }

        if (paceMinutes <= 0) return null

        val gamesLeft = (remaining.toMillis() / MILLIS_PER_MINUTE / paceMinutes).toInt()

        if (gamesLeft < MIN_GAMES) {
            // The board is effectively closed: whoever is in the zone stays
            // there, and whoever is not cannot get there.
            return if (pointsToPrizeZone == null) 100 else 0
        }

        val winnable = gamesLeft * TournamentScoring.WIN_POINTS

        val ratio =
            if (pointsToPrizeZone != null) {
                1.0 - pointsToPrizeZone.toDouble() / winnable
            } else {
                (cushion ?: 0).toDouble() / winnable
            }

        return (ratio.coerceIn(0.0, 1.0) * 100).toInt()
    }

    /**
     * Roughly how long one game takes, from its time control.
     *
     * Both clocks can run out, and an increment is paid per move, so a full game
     * is about twice the base plus the increment over a typical game length.
     * Only used before a player has finished anything — after that their own
     * pace is a better answer than any formula.
     */
    private fun expectedGameMinutes(
        timeBaseMs: Int,
        timeIncrementMs: Int,
    ): Double {
        val millis = 2.0 * timeBaseMs + TYPICAL_MOVES * 2.0 * timeIncrementMs

        return (millis / MILLIS_PER_MINUTE).coerceAtLeast(1.0)
    }

    private const val MILLIS_PER_MINUTE = 60_000.0
    private const val TYPICAL_MOVES = 40
}
