package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal
import java.util.Date

/**
 * A statement of what a user is about to send, so the deposit screen can say
 * "send exactly $25", watch it land, and name an under- or overpayment instead
 * of leaving the user to compare numbers themselves.
 *
 * **It is reporting only, and nothing here gates money.** An inbound transfer is
 * credited in full at face value whether or not it matches an intent, whether or
 * not the intent has lapsed, and whether or not one was ever created. The
 * crediting path does not read this table at all. That is what lets attachment
 * be best-effort: the worst a race can do is draw the wrong screen.
 *
 * The address is carried rather than looked up, so one response gives the wizard
 * everything it needs. Deposit addresses are permanent — an intent expiring
 * rotates nothing.
 */
@Entity
@Table(
    name = "crypto_deposit_intents",
    indexes = [
        Index(name = "idx_crypto_deposit_intents_user", columnList = "user_id, created_at"),
    ],
)
class CryptoDepositIntent(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "address_id", referencedColumnName = "id", nullable = false)
    val address: CryptoAddress,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,
    @Column(name = "expected_amount_usd", nullable = false, precision = 18, scale = 4)
    val expectedAmountUsd: BigDecimal,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: CryptoDepositIntentStatus = CryptoDepositIntentStatus.OPEN,
    /**
     * When this stops accepting new arrivals. Expiry is this timestamp against
     * the clock, not a status — so it needs no scheduler and cannot get stuck.
     */
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Date,
    @Column(name = "closed_at")
    val closedAt: Date? = null,
) : AbstractEntity()

fun CryptoDepositIntent.copy(
    status: CryptoDepositIntentStatus = this.status,
    closedAt: Date? = this.closedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CryptoDepositIntent =
    CryptoDepositIntent(
        id = this.id,
        user = this.user,
        address = this.address,
        network = this.network,
        token = this.token,
        expectedAmountUsd = this.expectedAmountUsd,
        status = status,
        expiresAt = this.expiresAt,
        closedAt = closedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
