package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import jakarta.validation.constraints.NotNull

/** Who somebody watching a live board thinks will win it (EG-870). */
enum class TournamentBoardVotePick {
    WHITE,
    DRAW,
    BLACK,
}

/**
 * One account's call on one live tournament board.
 *
 * One per account per board, by the unique constraint, and never changed: the
 * first call is the one that counts. Written only through
 * [TournamentBoardVoteRepository.castVote]; the entity is here so the schema
 * has a mapped owner.
 */
@Entity
@Table(
    name = "tournament_board_votes",
    uniqueConstraints = [UniqueConstraint(columnNames = ["game_id", "user_id"])],
)
class TournamentBoardVote(
    /** Identity: the native insert names no id, so the column supplies one. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "tournament_id", nullable = false, length = 64)
    val tournamentId: String,
    @Column(name = "game_id", nullable = false, length = 16)
    val gameId: String,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false, length = 8)
    @Enumerated(EnumType.STRING)
    val pick: TournamentBoardVotePick,
) : AbstractEntity()

/** The body of `POST /tournaments/{id}/boards/{gameId}/vote`. */
data class TournamentBoardVoteRequestDto(
    @field:NotNull val pick: TournamentBoardVotePick?,
)

/**
 * One board's split, with the viewer's own call — null for a guest or for
 * somebody who has not voted.
 */
data class TournamentBoardVoteDto(
    val gameId: String,
    val white: Long,
    val draw: Long,
    val black: Long,
    val mine: TournamentBoardVotePick?,
)

/**
 * A board's split as it travels on `/topic/tournament/{id}/votes`. The topic is
 * public, so it carries the counts and nobody's call.
 */
data class TournamentBoardVoteStompDto(
    val gameId: String,
    val white: Long,
    val draw: Long,
    val black: Long,
)
