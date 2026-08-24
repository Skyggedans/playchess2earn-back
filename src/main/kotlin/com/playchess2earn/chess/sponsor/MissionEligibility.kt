package com.playchess2earn.chess.sponsor

import java.time.Duration
import java.time.Instant

/**
 * Whether one player may earn from one mission.
 *
 * **Pure**: no repositories, no clock, no Spring. Everything it needs arrives
 * as a [MissionCandidate], and the resolver that builds one is the only thing
 * that touches a database. That pairing is `TournamentEligibility` +
 * `TournamentEntrantResolver`, and it exists for the reason that one gives:
 * the "may I" path and the "why not" path must be the same code, or a player is
 * told one thing and the server does another.
 *
 * Evaluated twice — when a claim row is created, and again before it is paid.
 * Reputation can fall in between, and paying a farm account because it was
 * clean an hour ago is the same as having no floor at all.
 *
 * An ineligible player is shown **nothing**, not a greyed-out row. That is the
 * point of the floor: a farm account must not learn what it is missing.
 */
object MissionEligibility {
    fun evaluate(
        mission: SponsorMission,
        candidate: MissionCandidate,
        now: Instant,
    ): MissionEligibilityVerdict {
        if (!mission.status.isOpen) return MissionEligibilityVerdict.MISSION_CLOSED
        if (candidate.isLocked) return MissionEligibilityVerdict.ACCOUNT_LOCKED

        if (candidate.reputation < mission.minReputation) {
            return MissionEligibilityVerdict.REPUTATION_TOO_LOW
        }

        val age = Duration.between(candidate.registeredAt, now).toDays()

        if (age < mission.minAccountAgeDays) return MissionEligibilityVerdict.ACCOUNT_TOO_NEW

        if (mission.requiresJoinedEvent && !candidate.hasJoinedEvent) {
            return MissionEligibilityVerdict.NOT_IN_THE_EVENT
        }

        return MissionEligibilityVerdict.ELIGIBLE
    }
}

/**
 * Everything about a player a mission is allowed to look at.
 *
 * Note what is not here: no rating, no results, no placings. A mission cannot
 * discriminate on how well somebody plays, only on whether their account is old
 * enough and clean enough to be paid.
 */
data class MissionCandidate(
    val userId: Long,
    val reputation: Int,
    val registeredAt: Instant,
    val isLocked: Boolean,
    val hasJoinedEvent: Boolean,
)

/** Why a player does or does not see a mission. */
enum class MissionEligibilityVerdict {
    ELIGIBLE,
    MISSION_CLOSED,
    ACCOUNT_LOCKED,
    REPUTATION_TOO_LOW,
    ACCOUNT_TOO_NEW,
    NOT_IN_THE_EVENT,
    ;

    val isEligible: Boolean get() = this == ELIGIBLE
}
