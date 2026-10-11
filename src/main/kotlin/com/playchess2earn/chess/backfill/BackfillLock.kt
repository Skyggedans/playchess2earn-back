package com.playchess2earn.chess.backfill

import java.time.Duration

/**
 * Keeps the boot backfills of two replicas from running at once (EG-530).
 *
 * Both replicas start together on a deploy, and each ran every repair: both
 * planned before either wrote, so both applied the same plan and both
 * journalled it. With the rating history empty that replays every staked game
 * into the ratings twice. Under the lock the second replica plans only once
 * the first has committed, and finds nothing left to change.
 */
fun interface BackfillLock {
    /**
     * Runs [work] holding the lock, after waiting up to [wait] for it. False,
     * with [work] not run, when another replica held it all that time.
     */
    fun runHolding(
        wait: Duration,
        work: () -> Unit,
    ): Boolean
}
