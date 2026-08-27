package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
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
 * A code that was e-mailed, and the one withdrawal it authorises.
 *
 * Neither the code nor the destination is here. [codeHash] is BCrypt and
 * [requestHash] is a digest of the tuple the code is good for, so this row can
 * answer "does this code authorise this request" without holding a second
 * plaintext copy of anybody's payout address.
 *
 * Not a data class, so the default `toString` is `ClassName@hash` and no hash
 * can be printed by accident.
 */
@Entity
@Table(
    name = "crypto_withdrawal_confirmations",
    indexes = [
        Index(name = "idx_crypto_withdrawal_confirmations_user", columnList = "user_id, created_at"),
    ],
)
class CryptoWithdrawalConfirmation(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(name = "code_hash", nullable = false, length = 72)
    val codeHash: String,
    @Column(name = "request_hash", nullable = false, length = 64)
    val requestHash: String,
    @Column(name = "amount_usd", nullable = false, precision = 18, scale = 4)
    val amountUsd: BigDecimal,
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Date,
    @Column(nullable = false)
    val attempts: Int = 0,
    @Column(name = "consumed_at")
    val consumedAt: Date? = null,
) : AbstractEntity() {
    fun copy(
        attempts: Int = this.attempts,
        consumedAt: Date? = this.consumedAt,
    ) = CryptoWithdrawalConfirmation(
        id = this.id,
        user = this.user,
        codeHash = this.codeHash,
        requestHash = this.requestHash,
        amountUsd = this.amountUsd,
        expiresAt = this.expiresAt,
        attempts = attempts,
        consumedAt = consumedAt,
    )
}
