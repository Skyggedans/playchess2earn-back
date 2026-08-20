package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.util.*


@Entity
@Table(
    name = "tokens",
    // Declared here rather than in a migration: `tokens` is created by
    // ddl-auto, and Flyway runs first -- so on a fresh database a migration
    // indexing this table would find nothing there and skip forever.
    // Redemption looks a token up by value on every click; expiry sweeps and
    // re-issues read (user_id, type). Neither had an index.
    uniqueConstraints = [UniqueConstraint(name = "uq_tokens_token", columnNames = ["token"])],
    indexes = [Index(name = "idx_tokens_user_type", columnList = "user_id, type")],
)
class Token(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column
    val token: String,

    @Column
    val userId: Long,

    /** What this token may be redeemed for. See [TokenType]. */
    @Column
    @Enumerated(EnumType.STRING)
    val type: TokenType,

    /**
     * When this token stops being redeemable.
     *
     * Stored rather than derived from `createdAt` at read time: the lifetime is a
     * property of the token as issued, so changing [TokenType.lifetimeMillis]
     * later must not retroactively extend or expire links already in inboxes.
     */
    @Column
    val expiresAt: Date,
) : AbstractEntity() {
    constructor(user: User, type: TokenType) : this(
        id = null,
        token = UUID.randomUUID().toString(),
        userId = user.id!!,
        type = type,
        expiresAt = Date(System.currentTimeMillis() + type.lifetimeMillis)
    )

    fun isExpired(now: Date = Date()): Boolean = expiresAt.before(now)
}

fun Token.copy(
    token: String = this.token,
    userId: Long = this.userId,
    type: TokenType = this.type,
    expiresAt: Date = this.expiresAt
): Token = Token(
    id = this.id,
    token = token,
    userId = userId,
    type = type,
    expiresAt = expiresAt
)
