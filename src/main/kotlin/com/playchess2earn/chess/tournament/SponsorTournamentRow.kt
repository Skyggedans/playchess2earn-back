package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.Speed
import java.math.BigDecimal
import java.time.Instant

/**
 * One of a brand's events, as its public page draws it.
 *
 * A plain data class in the module's **root** package, which is `tournament`'s
 * default public API — so `sponsor` can read it without a `@NamedInterface` on
 * a `dto` sub-package, and without either module learning the other's DTOs.
 *
 * This direction is a direct call rather than a port. The brand page needs
 * names, pools, entrant counts and winners grouped into live, upcoming and
 * past; expressing that as a port would mean re-declaring most of
 * `TournamentCardDto` inside `sponsor`. The thin direction — one question about
 * a brand — is the one that got a port.
 *
 * [pool] is computed, not read from `tournaments.pot`: `pot` is only written at
 * settlement, so a live or scheduled event would report zero.
 */
data class SponsorTournamentRow(
    val id: String,
    val name: String,
    val slug: String,
    val speed: Speed,
    val timeBaseMs: Int,
    val timeIncrementMs: Int,
    val startsAt: Instant,
    /** When the arena closes: a live row counts down to it, a past one ended then. */
    val endsAt: Instant,
    val status: TournamentStatus,
    /** An event for junior players; see [Tournament.youth]. */
    val youth: Boolean,
    /** What kind of event it is, read off [Tournament.eventClass]. */
    val eventClass: EventClass,
    val entrants: Long,
    val pool: BigDecimal,
    val sponsorBoost: BigDecimal,
    /** Set only once somebody has actually won it. */
    val winnerNickname: String?,
    /** The winner's avatar; null when nobody has won it or the winner has none. */
    val winnerAvatarUrl: String?,
)
