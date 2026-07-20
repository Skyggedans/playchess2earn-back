package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*


/**
 * Write side for trophies: materialises a user's progress rows and marks them
 * stale when something happened that could have moved them.
 */
@Service
class TrophyService(
    private val trophyProgressRepository: TrophyProgressRepository,
    private val trophyComputer: TrophyComputer,
) {
    /**
     * Recomputes every trophy for [user] and upserts the rows, returning them.
     *
     * Statically locked trophies are stored at zero without being measured —
     * there is nothing to measure, and writing the row anyway keeps "19 rows per
     * user" true, so the read path never has to special-case a gap.
     */
    @Transactional
    fun recompute(user: User): List<TrophyProgress> {
        val existing = user.id
            ?.let { trophyProgressRepository.findAllByUserId(it) }
            ?.associateBy { it.key }
            ?: emptyMap()

        val now = Date()

        val rows = TrophyCatalog.ALL.map { definition ->
            val measurement = if (definition.lock != null) {
                TrophyMeasurement(have = 0)
            } else {
                trophyComputer.measure(user, definition.key)
            }

            existing[definition.key]?.copy(
                have = measurement.have,
                rival = measurement.rival,
                lockReason = measurement.lock,
                computedAt = now,
            ) ?: TrophyProgress(
                user = user,
                key = definition.key,
                have = measurement.have,
                rival = measurement.rival,
                lockReason = measurement.lock,
                computedAt = now,
            )
        }

        return trophyProgressRepository.saveAll(rows)
    }

    /**
     * Marks [userId]'s trophies for recomputation on next read.
     *
     * A single bulk update rather than a recompute: this runs on the game-finish
     * path, and ~10 history-scanning queries per player do not belong in the
     * game transaction. The mark rolls back with the game save, which is the
     * behaviour we want — an unsaved game must not invalidate anything.
     */
    @Transactional
    fun markStale(userId: Long) {
        trophyProgressRepository.markStale(userId)
    }
}
