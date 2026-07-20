package com.playchess2earn.chess.trophy


/**
 * The stable identity of a trophy. Keys are the contract with the client, which
 * turns each one into a name, a description and a unit via its own i18n — the
 * wire carries the key and the numbers, never the prose.
 *
 * A growing enum: the `trophy_progress.trophy_key` column deliberately has no
 * CHECK constraint, so adding a member here needs no migration (V16 documents
 * the alternative — `notifications.type` took six migrations purely to widen
 * its CHECK).
 */
enum class TrophyKey {
    // mastery
    CLIMBER,
    STREAK,
    GIANT_KILLER,

    // grind
    MARATHON,
    ALL_ROUNDER,
    NIGHT_OWL,

    // earnings
    FIRST_CASH,
    HIGH_ROLLER,
    COMEBACK,

    // tournaments
    DEBUT,
    PODIUM,
    CHAMPION,

    // social
    CIRCLE,
    DUO,
    RIVALRY,
    RECRUITER,

    // fairplay
    CLEAN_HANDS,
    GOOD_SPORT,
    JUROR,
}
