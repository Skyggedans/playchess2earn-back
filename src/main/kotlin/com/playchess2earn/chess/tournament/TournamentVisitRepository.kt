package com.playchess2earn.chess.tournament

import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate

interface TournamentVisitRepository : JpaRepository<TournamentVisit, Long> {
    /** Distinct devices that opened this tournament's page on [day]. */
    fun countByTournamentIdAndDay(
        tournamentId: String,
        day: LocalDate,
    ): Long
}
