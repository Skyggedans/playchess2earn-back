package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.reputation.dto.ReputationDto
import com.playchess2earn.chess.reputation.dto.ReputationEventDto
import com.playchess2earn.chess.reputation.dto.ReputationTrendPointDto
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.shared.reputation.ReputationBand
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneOffset


/**
 * Read side for the profile Reputation tab: current score/band, the full event
 * history, and a derived 12-month trend.
 */
@Service
class ReputationQueryService(
    private val userRepository: UserRepository,
    private val reputationEventRepository: ReputationEventRepository,
) {
    fun getReputation(userId: Long): ReputationDto {
        val user = userRepository.findById(userId).orElseThrow {
            IllegalArgumentException("No user with id $userId")
        }

        val score = user.reputation
        val events = reputationEventRepository.findAllByUserIdOrderByCreatedAtDesc(userId)

        return ReputationDto(
            score = score,
            band = ReputationBand.of(score),
            trend = buildTrend(score, events),
        )
    }

    /**
     * Just the score, for the gating guard.
     *
     * Separate from [getReputation] because that one also builds a twelve-month
     * trend out of the full event history, and a stake check runs on every
     * staking request.
     */
    fun scoreFor(userId: Long): Int? = userRepository.findById(userId).orElse(null)?.reputation

    fun getEvents(userId: Long): List<ReputationEventDto> =
        reputationEventRepository.findAllByUserIdOrderByCreatedAtDesc(userId).map { e ->
            ReputationEventDto(
                id = e.id ?: 0L,
                delta = e.delta,
                reason = e.reason,
                source = e.source,
                caseId = e.caseId,
                gameId = e.gameId,
                createdAt = e.createdAt?.time ?: 0L,
            )
        }

    /**
     * Reconstruct one score point per month for the last 12 months by walking
     * the (descending) event log back from the current score: the score at a
     * month's end equals the current score minus every delta recorded after it.
     * Derived, not stored — clamping means it approximates the true historical
     * value; a snapshot table is the follow-up if exactness is ever required.
     */
    private fun buildTrend(
        currentScore: Int,
        eventsDesc: List<ReputationEvent>,
    ): List<ReputationTrendPointDto> {
        val now = Instant.now()
        val currentMonth = now.atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1)

        return (11 downTo 0).map { monthsAgo ->
            val monthStart = currentMonth.minusMonths(monthsAgo.toLong())
            // End of that month (for the current month, "now"); events at or
            // after it are subtracted to recover the end-of-month score.
            val boundary = if (monthsAgo == 0) {
                now
            } else {
                monthStart.plusMonths(1).atStartOfDay(ZoneOffset.UTC).toInstant()
            }

            val deltaAfter = eventsDesc
                .filter { e -> !(e.createdAt?.toInstant() ?: Instant.EPOCH).isBefore(boundary) }
                .sumOf { it.delta }

            ReputationTrendPointDto(
                at = monthStart.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                score = (currentScore - deltaAfter).coerceIn(0, 100),
            )
        }
    }
}
