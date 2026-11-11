package com.playchess2earn.chess.friend

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint

/**
 * One player blocking another (EG-734).
 *
 * Directed, and the blocker's alone: [blockerId] wrote it and only they remove
 * it. One row per pair and direction, written once and never updated.
 *
 * What it closes is contact — a direct message, a friend request, a challenge —
 * and it closes it both ways, so the blocker cannot open a thread the other
 * side could not answer. What it deliberately does not touch is who may sit
 * down at whose open board: keeping a player out of the lobby or a pairing is
 * choosing one's opponents, which is the rating range's business (EG-723).
 *
 * Both ids are plain scalars with no foreign key, as `GameBookmark.gameId` is:
 * a block must never be what stops an account from being deleted.
 */
@Entity
@Table(
    name = "user_blocks",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_user_blocks_blocker_blocked", columnNames = ["blocker_id", "blocked_id"]),
    ],
    indexes = [Index(name = "idx_user_blocks_blocked", columnList = "blocked_id, blocker_id")],
)
class UserBlock(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "blocker_id", nullable = false)
    val blockerId: Long,
    @Column(name = "blocked_id", nullable = false)
    val blockedId: Long,
) : AbstractEntity()
