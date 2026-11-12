package com.playchess2earn.chess.tournament

import jakarta.validation.constraints.NotNull

/** What somebody watching an arena may say without typing (EG-742). */
enum class TournamentReactionKind {
    FIRE,
    CLAP,
    WOW,
    GG,
}

/** The body of `POST /tournaments/{id}/reactions`. */
data class TournamentReactionDto(
    @field:NotNull val kind: TournamentReactionKind?,
)

/**
 * A reaction as it travels on `/topic/tournament/{id}/reactions`.
 *
 * The topic is public — a guest may watch a running arena — so the frame says
 * what was felt and when, and not by whom.
 */
data class TournamentReactionStompDto(
    val kind: TournamentReactionKind,
    val at: Long,
)
