package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.ChatMessageType
import jakarta.persistence.*

@Entity
@Table(name = "chat_mesages")
class ChatMessage(
    @Id
    val id: Long? = null,

    @Column
    @Enumerated(EnumType.STRING)
    val type: ChatMessageType,

    @Column
    val content: String? = null,

//    @OneToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
//    @JoinColumn(name = "game_id", referencedColumnName = "id", nullable = true)
//    val game: Game,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "from_user_id", referencedColumnName = "id", nullable = true)
    val fromUser: User? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "to_user_id", referencedColumnName = "id", nullable = true)
    val toUser: User,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "game_last_move_id", referencedColumnName = "id", nullable = true)
    val gameLastMove: GameMove? = null,

    @Column
    val read: Boolean = false,
) : AbstractEntity()