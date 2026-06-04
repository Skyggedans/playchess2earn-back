package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.enums.CryptoToken
import com.playchess2earn.chess.enums.CryptoWithdrawalStatus
import jakarta.persistence.*
import java.math.BigDecimal
import java.util.Date

/**
 * Запрос пользователя на вывод средств в крипте.
 *
 * Создаётся в статусе [CryptoWithdrawalStatus.REQUESTED]. Средства резервируются в
 * `UserBalance.pendingAmount` сразу при создании запроса (защита от двойной траты).
 * Фактическая отправка транзакции — только после одобрения (см. жизненный цикл статусов).
 *
 * Поля аудита:
 *   - [approvedBy] — id админа, который одобрил (если ручное одобрение).
 *   - [rejectionReason] — текст отказа (для FAQ / поддержки).
 *   - [networkFee] — фактическая сетевая комиссия, заполняется после отправки tx.
 */
@Entity
@Table(
    name = "crypto_withdrawals",
    indexes = [
        Index(name = "ix_crypto_withdrawal_user", columnList = "user_id"),
        Index(name = "ix_crypto_withdrawal_status", columnList = "status"),
    ],
)
class CryptoWithdrawal(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "network", nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    @Column(name = "token", nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,

    @Column(name = "to_address", nullable = false, length = 64)
    val toAddress: String,

    @Column(name = "amount", nullable = false, precision = 36, scale = 18)
    val amount: BigDecimal,

    @Column(name = "amount_usd", nullable = false, precision = 18, scale = 4)
    val amountUsd: BigDecimal,

    @Column(name = "network_fee", precision = 36, scale = 18)
    var networkFee: BigDecimal? = null,

    @Column(name = "status", nullable = false)
    @Enumerated(EnumType.STRING)
    var status: CryptoWithdrawalStatus,

    @Column(name = "approved_at")
    var approvedAt: Date? = null,

    @Column(name = "approved_by")
    var approvedBy: Long? = null,

    @Column(name = "processed_at")
    var processedAt: Date? = null,

    @Column(name = "tx_hash", length = 80)
    var txHash: String? = null,

    @Column(name = "rejection_reason", length = 500)
    var rejectionReason: String? = null,
) : AbstractEntity()
