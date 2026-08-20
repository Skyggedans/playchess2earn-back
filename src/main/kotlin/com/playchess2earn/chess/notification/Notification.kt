package com.playchess2earn.chess.notification

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*


@Entity
@Table(
    name = "notifications",
    // The feed reads "this user's notifications, newest first" on every bell
    // open and every page of history. The table carried no index at all, so
    // that was a sequential scan over every notification ever sent.
    indexes = [
        Index(name = "idx_notifications_to_user_created", columnList = "to_user_id, created_at"),
    ],
)
class Notification(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column
    @Enumerated(EnumType.STRING)
    val type: NotificationType,

    @Column
    val message: String? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "lobby_game_id", referencedColumnName = "id", nullable = true)
    val lobbyGame: LobbyGame? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "from_user_id", referencedColumnName = "id", nullable = true)
    val fromUser: User? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "to_user_id", referencedColumnName = "id", nullable = false)
    val toUser: User,

    /**
     * What the notification points at, when that is not the [lobbyGame] the
     * entity already carries: a tournament id, a tribunal case id, a deposit
     * id. Read by `NotificationService.linkFor` to build the client route.
     *
     * Nullable and untyped on purpose — a row written before this column
     * existed has none, and the link falls back to the home route rather than
     * failing. The pairing of type to id is decided at the one place that
     * creates each type.
     */
    @Column
    val targetId: String? = null,

    @Column
    val read: Boolean = false,
) : AbstractEntity()