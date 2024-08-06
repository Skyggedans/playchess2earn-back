package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.ChatMessageType
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy
import org.springframework.cache.annotation.Cacheable
import java.io.Serializable
import java.util.*


@Embeddable
private data class ChatMessageId(
    val toUserId: Long,
    val createdAt: Date?
) : Serializable

@Entity
@Table(name = "chat_messages")
@IdClass(ChatMessageId::class)
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
class ChatMessage(
    @Id
    @Column(name = "to_user_id")
    val toUserId: Long,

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
    val toUser: User,

    @ManyToOne(cascade = [CascadeType.MERGE], fetch = FetchType.LAZY, optional = true)
    @JoinColumns(
        JoinColumn(name = "game_move_game_id", referencedColumnName = "game_id"),
        JoinColumn(name = "game_move_number", referencedColumnName = "number")
    )
    val gameMove: GameMove? = null,

    @Column
    val read: Boolean = false,
) : AbstractEntity()