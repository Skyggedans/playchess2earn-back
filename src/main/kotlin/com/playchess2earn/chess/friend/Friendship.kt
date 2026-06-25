package com.playchess2earn.chess.friend

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*


/**
 * A directed friendship edge. A PENDING row is an outstanding friend request
 * from [requester] to [addressee]; ACCEPTED means they are friends. Friendship
 * is symmetric once accepted — query both directions.
 */
@Entity
@Table(
    name = "friendships",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["requester_id", "addressee_id"]),
    ],
)
class Friendship(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "requester_id", referencedColumnName = "id", nullable = false)
    val requester: User,

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "addressee_id", referencedColumnName = "id", nullable = false)
    val addressee: User,

    @Column
    @Enumerated(EnumType.STRING)
    var status: FriendshipStatus = FriendshipStatus.PENDING,
) : AbstractEntity()
