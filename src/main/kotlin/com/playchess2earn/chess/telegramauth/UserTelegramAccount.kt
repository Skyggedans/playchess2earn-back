package com.playchess2earn.chess.telegramauth

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.util.*

/**
 * A Telegram user id an account signed in with, proven by `initData` the bot
 * token signed. Its own table, like `user_wallets`: an authentication factor
 * needs a trail, and one Telegram id belongs to exactly one account -- the
 * unique index holds that against two first launches racing.
 */
@Entity
@Table(
    name = "user_telegram_accounts",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_user_telegram_accounts_telegram_id", columnNames = ["telegram_id"]),
    ],
    indexes = [Index(name = "idx_user_telegram_accounts_user", columnList = "user_id")],
)
class UserTelegramAccount(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "telegram_id", nullable = false)
    val telegramId: Long,
    @Column(name = "linked_at", nullable = false)
    val linkedAt: Date,
    @Column(name = "last_used_at")
    val lastUsedAt: Date? = null,
) : AbstractEntity()
