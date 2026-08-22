package com.playchess2earn.chess.tournament

import java.math.BigDecimal
import java.time.Instant

/** Which entry condition a requirement result is about. */
enum class TournamentRequirementKey {
    MIN_GAMES,
    RATING_RANGE,
    MIN_REPUTATION,
    CLUB_MEMBER,
    RECORDING_CONSENT,
    BALANCE,
    ACCOUNT_NOT_LOCKED,

    /**
     * The viewer's reputation band bars them from tournaments entirely.
     *
     * Distinct from [MIN_REPUTATION], which is a floor the ORGANISER set on their
     * own event and which most tournaments do not set at all. This one is the
     * platform's, it is unconditional, and it needs its own copy — "the host wants
     * 80+" and "your account is restricted" are not the same sentence.
     */
    REPUTATION_BAND,
}

/**
 * One entry condition and whether the viewer meets it.
 *
 * [current], [atLeast] and [atMost] are the raw numbers behind the verdict
 * ("you have 12 / 20"). No user-facing copy travels on the wire — the client
 * renders the label and the fix hint from its own translations keyed on [key],
 * so the two never drift out of sync across a release.
 */
data class TournamentRequirement(
    val key: TournamentRequirementKey,
    val met: Boolean,
    val current: Int? = null,
    val atLeast: Int? = null,
    val atMost: Int? = null,
)

/** Everything the eligibility evaluator needs about one viewer, already looked up. */
data class TournamentEntrant(
    val userId: Long,
    /** Glicko-2 rating in this tournament's (variant, speed) category. */
    val rating: Int,
    val gamesPlayed: Int,
    val reputation: Int,
    val accountLocked: Boolean,
    /**
     * Whether the viewer's reputation band lets them into tournaments at all.
     *
     * A resolved boolean, not a threshold to compare here, so [TournamentEligibility]
     * stays a pure object with no properties and no port — which is its whole
     * design. The band and the cutoff are the resolver's business.
     */
    val bandAllowsTournaments: Boolean,
    val balanceCovers: Boolean,
    val hasRecordingConsent: Boolean,
)

/** The full verdict for one viewer against one tournament. */
data class TournamentEligibilityResult(
    val requirements: List<TournamentRequirement>,
    val joined: Boolean,
    val lateJoinOpen: Boolean,
    val full: Boolean,
) {
    val eligible: Boolean
        get() = requirements.all { it.met }

    /** How many conditions still stand between the viewer and the Join button. */
    val remaining: Int
        get() = requirements.count { !it.met }
}

/**
 * Decides whether a player may enter a tournament.
 *
 * Deliberately pure: it takes an already-resolved [TournamentEntrant] and
 * returns a verdict, with no repositories and no clock of its own. That is what
 * lets one implementation serve both callers that must agree — the join guard,
 * which refuses entry, and the "Who can play" popover, which explains why —
 * and makes every boundary case unit-testable without a database.
 */
object TournamentEligibility {
    fun evaluate(
        tournament: Tournament,
        entrant: TournamentEntrant,
        joined: Boolean,
        playerCount: Long,
        now: Instant,
    ): TournamentEligibilityResult {
        val requirements = mutableListOf<TournamentRequirement>()

        requirements +=
            TournamentRequirement(
                key = TournamentRequirementKey.ACCOUNT_NOT_LOCKED,
                met = !entrant.accountLocked,
            )

        // Unconditional, unlike MIN_REPUTATION below: that one is gated on the
        // organiser having set a floor, and this is the platform's rule about who
        // may enter any tournament at all.
        requirements +=
            TournamentRequirement(
                key = TournamentRequirementKey.REPUTATION_BAND,
                met = entrant.bandAllowsTournaments,
            )

        if (tournament.minGamesPlayed > 0) {
            requirements +=
                TournamentRequirement(
                    key = TournamentRequirementKey.MIN_GAMES,
                    met = entrant.gamesPlayed >= tournament.minGamesPlayed,
                    current = entrant.gamesPlayed,
                    atLeast = tournament.minGamesPlayed,
                )
        }

        if (tournament.ratingMin != null || tournament.ratingMax != null) {
            val aboveFloor = tournament.ratingMin?.let { entrant.rating >= it } ?: true
            val belowCeiling = tournament.ratingMax?.let { entrant.rating <= it } ?: true

            requirements +=
                TournamentRequirement(
                    key = TournamentRequirementKey.RATING_RANGE,
                    met = aboveFloor && belowCeiling,
                    current = entrant.rating,
                    atLeast = tournament.ratingMin,
                    atMost = tournament.ratingMax,
                )
        }

        if (tournament.minReputation > 0) {
            requirements +=
                TournamentRequirement(
                    key = TournamentRequirementKey.MIN_REPUTATION,
                    met = entrant.reputation >= tournament.minReputation,
                    current = entrant.reputation,
                    atLeast = tournament.minReputation,
                )
        }

        // Clubs do not exist as a module yet. The term is stored and shown so an
        // organizer's intent survives, but nothing can verify membership, and
        // refusing everyone would be worse than admitting everyone.
        if (tournament.clubOnly) {
            requirements += TournamentRequirement(key = TournamentRequirementKey.CLUB_MEMBER, met = true)
        }

        if (tournament.recordingMode == TournamentRecordingMode.REQUIRED) {
            requirements +=
                TournamentRequirement(
                    key = TournamentRequirementKey.RECORDING_CONSENT,
                    met = entrant.hasRecordingConsent,
                )
        }

        // Only a fee the player has not already paid needs covering.
        if (tournament.prizeModel.chargesEntry && !joined && tournament.entryFee > BigDecimal.ZERO) {
            requirements += TournamentRequirement(key = TournamentRequirementKey.BALANCE, met = entrant.balanceCovers)
        }

        return TournamentEligibilityResult(
            requirements = requirements,
            joined = joined,
            lateJoinOpen = tournament.status == TournamentStatus.RUNNING && tournament.acceptsEntriesAt(now),
            full = playerCount >= tournament.maxPlayers,
        )
    }
}
