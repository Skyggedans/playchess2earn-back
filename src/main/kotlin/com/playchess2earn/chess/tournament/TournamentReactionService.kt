package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.time.Instant

/**
 * Reactions to a running arena (EG-742).
 *
 * Fanned out to everyone on the arena's page and kept nowhere. A reaction names
 * nobody, which is what lets it ride a public topic, and it is worth nothing a
 * minute later, so there is no row for it.
 */
@Service
class TournamentReactionService(
    private val tournamentRepository: TournamentRepository,
    private val limiter: TournamentReactionLimiter,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * Sends [kind] to everyone watching [tournamentId].
     *
     * False when the reaction was dropped for being one too many: the caller
     * answers the same either way, because telling a tapping finger it has been
     * rate-limited teaches nothing and reads as an error.
     */
    fun react(
        userId: Long,
        tournamentId: String,
        kind: TournamentReactionKind,
    ): Boolean {
        val tournament =
            tournamentRepository.findById(tournamentId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Tournament not found")
            }

        if (!tournament.status.isLive) {
            throw ApiException(HttpStatus.CONFLICT, "This tournament is not being played")
        }

        if (!limiter.allows(userId)) return false

        eventPublisher.publishEvent(
            StompSendEvent(
                String.format(TOPIC_REACTIONS, tournamentId),
                TournamentReactionStompDto(kind = kind, at = Instant.now().toEpochMilli()),
            ),
        )

        return true
    }

    companion object {
        // Under the /topic/tournament subscribe rule, which already lets a guest in.
        const val TOPIC_REACTIONS = "/topic/tournament/%s/reactions"
    }
}
