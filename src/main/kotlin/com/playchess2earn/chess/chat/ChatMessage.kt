package com.playchess2earn.chess.chat

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import org.hibernate.annotations.CacheConcurrencyStrategy
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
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
    // text, not the varchar(255) ddl-auto infers from an unqualified String:
    // exceeding that threw a DataIntegrityViolationException, which is not a
    // StompException, so ControllerAdvice never routed it and the sender was
    // told nothing at all. V62 widens it on databases that already exist.
    @Column(columnDefinition = "text")
    val content: String? = null,
    // Nullable: SYSTEM messages can be posted while a table is still waiting for
    // an opponent, before the Game row exists. The stable room key is
    // [lobbyGameId] (Game shares the LobbyGame primary key via @MapsId).
    @ManyToOne(fetch = FetchType.LAZY, optional = true)
    @JoinColumn(name = "game_id", referencedColumnName = "id")
    val game: Game? = null,
    // The chat room id — the lobby/game id, identical across the whole
    // lifecycle. Always set, even when game is null (waiting phase). All history
    // and broadcasts key on this rather than the game association.
    @Column(name = "lobby_game_id", nullable = false)
    val lobbyGameId: String = "",
    // SYSTEM messages: the stable code (the client's i18n key) and its
    // parameters; content carries the server-rendered fallback. Null/empty for
    // ordinary player/spectator messages.
    @Column(name = "system_code")
    val systemCode: String? = null,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "params", columnDefinition = "jsonb")
    val params: Map<String, String> = emptyMap(),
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
        JoinColumn(name = "game_move_round_number", referencedColumnName = "round_number"),
    )
    val gameMove: GameMove? = null,
    @ManyToOne(fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "reply_to_id", referencedColumnName = "id", nullable = true)
    val replyTo: ChatMessage? = null,
    @Column
    val read: Boolean = false,
    // Set when a CHAT_ABUSE verdict resolves GUILTY against this message. The
    // row is kept — it is the evidence behind a case, and a case is appealable —
    // but it stops being served to anybody.
    @Column(name = "hidden", nullable = false)
    val hidden: Boolean = false,
    /** The Tribunal case that hid it, so an appeal has something to reverse. */
    @Column(name = "hidden_by_case_id")
    val hiddenByCaseId: Long? = null,
) : AbstractEntity()
