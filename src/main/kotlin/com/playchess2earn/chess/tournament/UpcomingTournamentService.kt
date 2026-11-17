package com.playchess2earn.chess.tournament

import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant

/** One event a player is entered in that has not started yet (EG-765). */
data class UpcomingTournament(
    val id: String,
    val name: String,
    val startsAt: Instant,
    val prizeFund: BigDecimal,
)

/**
 * The events a player is entered in that start soon, for the weekly digest
 * (EG-765). Read as plain values, so the caller needs neither the entity nor
 * an open session.
 */
@Service
class UpcomingTournamentService(
    private val tournamentPlayerRepository: TournamentPlayerRepository,
) {
    @Transactional(readOnly = true)
    fun upcomingFor(
        userId: Long,
        from: Instant,
        to: Instant,
        limit: Int,
    ): List<UpcomingTournament> =
        tournamentPlayerRepository
            .findUpcomingOfPlayer(userId, from, to, PageRequest.of(0, limit))
            .map { UpcomingTournament(id = it.id, name = it.name, startsAt = it.startsAt, prizeFund = it.prizeFund) }
}
