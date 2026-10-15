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
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal

/**
 * A user's standing instruction: once their available balance rises above
 * [thresholdUsd], file a withdrawal of the excess to [toAddress].
 *
 * The destination is not free-form. It is only ever written after the service
 * has confirmed the triple already carries a COMPLETED withdrawal for this
 * user, because nothing at this step re-checks the person (KYC is a human
 * reading photos, the withdrawal confirmation is an e-mailed code that is off
 * by default, and there is no TOTP) — a stored free-form payout address would
 * let a stolen account drain itself to an address its owner never
 * chose, without a withdrawal form ever being seen.
 */
@Entity
@Table(
    name = "crypto_auto_withdrawals",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_crypto_auto_withdrawals_user", columnNames = ["user_id"]),
    ],
)
class CryptoAutoWithdrawal(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    val enabled: Boolean = false,
    @Column(name = "threshold_usd", nullable = false, precision = 18, scale = 2)
    val thresholdUsd: BigDecimal,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,
    @Column(name = "to_address", nullable = false)
    val toAddress: String,
) : AbstractEntity()
