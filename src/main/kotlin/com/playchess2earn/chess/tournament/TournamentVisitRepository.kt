package com.playchess2earn.chess.tournament

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.LocalDate

interface TournamentVisitRepository : JpaRepository<TournamentVisit, Long> {
    /** Distinct devices that opened this tournament's page on [day]. */
    fun countByTournamentIdAndDay(
        tournamentId: String,
        day: LocalDate,
    ): Long

    /**
     * Counts one open, or does nothing if this device has already been counted
     * today.
     *
     * Native and idempotent rather than save-and-catch. A constraint violation
     * caught in Kotlin still leaves the persistence context broken, so the
     * commit throws after the handler has returned — which is how a second
     * visit to the same page turned an ordinary read into a 409. `ON CONFLICT
     * DO NOTHING` never raises, so there is nothing to swallow.
     *
     * Returns the rows inserted (0 or 1); 0 is the already-counted case.
     */
    @IgnorableReturnValue
    @Modifying
    @Query(
        value =
            "insert into tournament_visits (tournament_id, visitor_key, day, created_at, updated_at) " +
                "values (:tournamentId, :visitorKey, :day, now(), now()) " +
                "on conflict (tournament_id, visitor_key, day) do nothing",
        nativeQuery = true,
    )
    fun recordVisit(
        tournamentId: String,
        visitorKey: String,
        day: LocalDate,
    ): Int
}
