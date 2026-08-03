package com.playchess2earn.chess.tournament

/**
 * Who runs a tournament — the lobby's "Tournament from" filter.
 *
 * [PLATFORM] events are the recurring house schedule (Hourly Blitz Arena and
 * friends), [COMMUNITY] is anything a player created, [CLUB] is a club event.
 * Stored rather than derived so the filter is an index lookup, not a predicate
 * over the organizer's roles.
 */
enum class TournamentSource {
    PLATFORM,
    COMMUNITY,
    CLUB,
}
