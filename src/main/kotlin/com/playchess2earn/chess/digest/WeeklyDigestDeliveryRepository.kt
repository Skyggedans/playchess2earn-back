package com.playchess2earn.chess.digest

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.util.Date

interface WeeklyDigestDeliveryRepository : JpaRepository<WeeklyDigestDelivery, Long> {
    /**
     * Takes [weekStart] for [userId]: 1 when this call is the one that sends
     * it, 0 when that week, or a later one, was already sent.
     *
     * One conflict-safe statement rather than a read and a save, so two runs
     * at once — a retry, a second replica past the lock — cannot both pass: the
     * second waits on the first's row and then finds its week taken.
     */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            INSERT INTO weekly_digest_deliveries (user_id, week_start, sent_at)
            VALUES (:userId, :weekStart, :sentAt)
            ON CONFLICT (user_id) DO UPDATE
               SET week_start = excluded.week_start,
                   sent_at = excluded.sent_at
             WHERE weekly_digest_deliveries.week_start < excluded.week_start
        """,
    )
    fun claim(
        @Param("userId") userId: Long,
        @Param("weekStart") weekStart: LocalDate,
        @Param("sentAt") sentAt: Date,
    ): Int
}
