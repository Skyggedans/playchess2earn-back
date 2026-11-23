package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.util.Date

/** One group of [ProfileActivityRepository.findDayRows]: rounds sharing a day, a stake flag and a posting's shape. */
interface ProfileActivityDayRow {
    val day: String
    val staked: Boolean
    val gameType: String
    val variant: String
    val timeLimit: String
    val timeBase: Int
    val timeIncrement: Int
    val rounds: Long
}

/**
 * The read behind the profile's daily activity strip (EG-812).
 *
 * Grouped in SQL so a year of a heavy player's history comes back as a few
 * hundred rows rather than every round. The posting's clock rides along
 * instead of a speed because the speed buckets live in `SpeedClassifier`, and
 * a second copy of the thresholds in SQL would drift from it.
 */
interface ProfileActivityRepository : Repository<GameRound, GameRoundId> {
    /**
     * `played_at` is a timestamptz, so `AT TIME ZONE 'UTC'` reads the UTC wall
     * clock whatever the session's zone — the same day the activity feed's
     * buckets use.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            SELECT to_char(s.played_at AT TIME ZONE 'UTC', 'YYYY-MM-DD') AS "day",
                   s.bet > 0                                            AS "staked",
                   s.game_type                                          AS "gameType",
                   s.variant                                            AS "variant",
                   s.time_limit                                         AS "timeLimit",
                   s.time_base                                          AS "timeBase",
                   s.time_increment                                     AS "timeIncrement",
                   count(*)                                             AS "rounds"
              FROM seat s
             WHERE s.played_at >= :since
             GROUP BY 1, 2, 3, 4, 5, 6, 7
        """,
    )
    fun findDayRows(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
        @Param("since") since: Date,
    ): List<ProfileActivityDayRow>
}
