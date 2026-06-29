package com.playchess2earn.chess.notification

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*


@Entity
@Table(name = "notifications")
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

    @Column
    val read: Boolean = false,
) : AbstractEntity()