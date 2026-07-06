package com.playchess2earn.chess.follow

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*


/**
 * A directed follow edge: [follower] follows [followee]. Unlike friendship,
 * following is unilateral and takes effect immediately — there is no request,
 * accept or decline. The unique pair keeps it idempotent (one edge per pair).
 */
@Entity
@Table(
    name = "follows",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["follower_id", "followee_id"]),
    ],
)
class Follow(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "follower_id", referencedColumnName = "id", nullable = false)
    val follower: User,

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "followee_id", referencedColumnName = "id", nullable = false)
    val followee: User,
) : AbstractEntity()
