package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * The only thing that reads a database on the eligibility path.
 *
 * Its partner, [MissionEligibility], is pure and decides. This resolves. The
 * split is the one `TournamentEntrantResolver` and `TournamentEligibility`
 * already draw, and for the same reason: the "may I earn this" path and the
 * "why can I not see it" path must run the same code, or a player is told one
 * thing and paid another.
 */
@Component
class MissionCandidateResolver(
    private val userRepository: UserRepository,
    private val lockProvider: AccountLockProvider,
    private val tournamentQueryService: TournamentQueryService,
) {
    /**
     * Null when there is no such account. Everything else is a fact the
     * evaluator weighs — this makes no judgements of its own.
     */
    @Transactional(readOnly = true)
    fun resolve(userId: Long, tournamentId: String?): MissionCandidate? {
        val user = userRepository.findById(userId).orElse(null) ?: return null

        return MissionCandidate(
            userId = userId,
            reputation = user.reputation,
            registeredAt = user.createdAt?.toInstant() ?: java.time.Instant.EPOCH,
            isLocked = lockProvider.lockFor(userId) != null,
            // Only asked when a mission cares. A campaign-wide mission has no
            // event to have joined, and asking anyway would be a query per
            // player per signal for an answer nobody reads.
            hasJoinedEvent = tournamentId != null &&
                tournamentQueryService.hasEntered(tournamentId, userId),
        )
    }
}
