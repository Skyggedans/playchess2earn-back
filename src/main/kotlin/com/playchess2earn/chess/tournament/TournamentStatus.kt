package com.playchess2earn.chess.tournament

/**
 * Lifecycle of an arena tournament.
 *
 * A tournament opens [SCHEDULED] and takes registrations until its start. At
 * [starts_at][Tournament.startsAt] it becomes [RUNNING] and the pairing tick
 * starts feeding players into real games. At [ends_at][Tournament.endsAt] it
 * moves to [FINISHING]: no new pairings are made, but boards already in flight
 * are allowed to play out — cutting a game short because the arena clock hit
 * zero would void a result the players earned. Once the last board closes (or
 * the finish grace runs out) it reaches [COMPLETED], which is when prizes settle.
 *
 * [CANCELED] is a tournament that never started — the organizer pulled it, or
 * too few players registered. Both refund every escrow.
 */
enum class TournamentStatus {
    SCHEDULED,
    RUNNING,
    FINISHING,
    COMPLETED,
    CANCELED,
    ;

    /** Whether the arena is over — no further pairing, scoring or entry. */
    val isTerminal: Boolean
        get() = this == COMPLETED || this == CANCELED

    /** Whether the tournament is on the clock (pairing may run). */
    val isLive: Boolean
        get() = this == RUNNING || this == FINISHING

    /**
     * Whether registration is structurally possible. Late join has its own
     * deadline on top of this — see [Tournament.lateJoinUntil].
     */
    val acceptsEntries: Boolean
        get() = this == SCHEDULED || this == RUNNING

    /** Whether escrow must be refunded rather than settled into a pot. */
    val isRefundable: Boolean
        get() = this == CANCELED
}
