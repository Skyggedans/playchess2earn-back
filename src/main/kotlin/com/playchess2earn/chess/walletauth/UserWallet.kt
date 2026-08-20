package com.playchess2earn.chess.walletauth

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.util.*

/**
 * An Ethereum address the owner has PROVEN control of, by signing a challenge.
 *
 * Deliberately its own table rather than a column on `users`:
 *
 * - it must never be confusable with a custodial address. `crypto_addresses`
 *   holds addresses WE derive and control; a `wallet_address` column on `users`
 *   is exactly the sort of thing that later gets read as a payout destination.
 * - one account may prove several addresses (hardware wallet plus hot wallet),
 *   while an address belongs to exactly one account -- which is what the unique
 *   index enforces, including against two sign-ups racing the same address.
 * - an authentication factor needs a trail and a way to revoke it. A column
 *   gives neither.
 */
@Entity
@Table(
    name = "user_wallets",
    uniqueConstraints = [UniqueConstraint(name = "uq_user_wallets_address", columnNames = ["address"])],
    indexes = [Index(name = "idx_user_wallets_user", columnList = "user_id")],
)
class UserWallet(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    /**
     * Lowercased, `0x`-prefixed, 40 hex characters.
     *
     * The ONLY comparable form. A checksummed row would silently stop matching
     * every subsequent lookup, so the database carries a CHECK saying the same.
     */
    @Column(nullable = false, length = 42)
    val address: String,
    /** The chain the proof was made on. Informational -- an EOA is chain-agnostic. */
    @Column(name = "chain_id", nullable = false)
    val chainId: Long,
    @Column(name = "linked_at", nullable = false)
    val linkedAt: Date,
    @Column(name = "last_used_at")
    val lastUsedAt: Date? = null,
) : AbstractEntity()
