package com.playchess2earn.chess.chat

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy
import org.springframework.cache.annotation.Cacheable
import java.util.*


@Entity
@Table(name = "chat_messages")
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
class ChatMessage(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,

    @Column
    @Enumerated(EnumType.STRING)
    val type: ChatMessageType,

    @Column
    val content: String? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "game_id", referencedColumnName = "id")
    val game: Game? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "from_user_id", referencedColumnName = "id", nullable = true)
    val fromUser: User? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "to_user_id", referencedColumnName = "id", nullable = true)
    val toUser: User? = null,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.LAZY, optional = true)
    @JoinColumns(
        JoinColumn(name = "game_move_game_id", referencedColumnName = "game_id"),
        JoinColumn(name = "game_move_number", referencedColumnName = "number"),
        JoinColumn(name = "game_move_round_number", referencedColumnName = "round_number")
    )
    val gameMove: GameMove? = null,

    @ManyToOne(fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "reply_to_id", referencedColumnName = "id", nullable = true)
    val replyTo: ChatMessage? = null,

    @Column
    val read: Boolean = false,
) : AbstractEntity()
