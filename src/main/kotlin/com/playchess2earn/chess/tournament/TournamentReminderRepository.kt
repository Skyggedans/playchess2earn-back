package com.playchess2earn.chess.tournament

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface TournamentReminderRepository : JpaRepository<TournamentReminder, Long> {
    fun existsByTournamentIdAndUserId(
        tournamentId: String,
        userId: Long,
    ): Boolean

    /** Rows deleted (0 or 1) — 0 when there was no reminder to drop, which is fine. */
    @IgnorableReturnValue
    fun deleteByTournamentIdAndUserId(
        tournamentId: String,
        userId: Long,
    ): Long

    /** Who asked to be told about this one — the other half of the reminder fan-out. */
    @Query("select r.user.id from TournamentReminder r where r.tournament.id = :tournamentId")
    fun subscriberIds(tournamentId: String): List<Long>

    /**
     * Which of [tournamentIds] the viewer is subscribed to, in one query.
     *
     * Per-row would put a round trip behind every line of the schedule, which is
     * the mistake `countsByTournamentIds` exists to avoid.
     */
    @Query(
        """
        select r.tournament.id from TournamentReminder r
        where r.tournament.id in :tournamentIds and r.user.id = :viewerId
        """,
    )
    fun remindedTournamentIds(
        tournamentIds: Collection<String>,
        viewerId: Long,
    ): List<String>
}
