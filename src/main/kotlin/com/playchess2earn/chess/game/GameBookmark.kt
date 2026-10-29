package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint

/**
 * One game a player marked to come back to (EG-655).
 *
 * A relation between a player and a game, not a column on either: two players
 * of the same board bookmark it independently, and a game's own row says
 * nothing about who cares about it. One row per pair, written once and never
 * updated — the only edit a bookmark has is being removed.
 *
 * [gameId] is a plain scalar with no foreign key, as `SeatCaptureConsent.lobbyId`
 * is: a bookmark must never be what blocks or cascades a game delete. The id is
 * IDENTITY, so no sequence is needed, and the unique key on (user_id, game_id)
 * is also the only lookup there is — "is this one of mine" and "which of this
 * page are mine" both read it left to right — so no other index is either.
 *
 * When it was marked is [AbstractEntity.createdAt]: for a row written once and
 * never updated, the insert's own stamp is the fact, and a second column
 * beside it would be two places to read the same thing from.
 */
@Entity
@Table(
    name = "game_bookmarks",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_game_bookmarks_user_game", columnNames = ["user_id", "game_id"]),
    ],
)
class GameBookmark(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "game_id", nullable = false, length = 16)
    val gameId: String,
) : AbstractEntity()
