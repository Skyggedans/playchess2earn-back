package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.CryptoDepositStatus
import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.enums.CryptoToken
import jakarta.persistence.*
import java.math.BigDecimal
import java.util.Date

/**
 * Лог входящей крипто-транзакции пользователя.
 *
 * Создаётся `CryptoEthDepositMonitor` / `CryptoTrxDepositMonitor` при обнаружении
 * Transfer-события на одном из адресов из [CryptoAddress]. Дальше проходит этапы
 * подтверждения, зачисления (см. [CryptoDepositStatus]) и sweep.
 *
 * Идемпотентность обеспечивается уникальностью (network, tx_hash, log_index).
 *
 * Поля денежных сумм:
 *   - [amount] — точное количество токена (precision 36, scale 18 — с запасом).
 *   - [amountUsd] — зафиксированный USD-эквивалент на момент детекции (для журнала и зачисления на баланс).
 */
@Entity
@Table(
    name = "crypto_deposits",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uk_crypto_deposit_tx",
            columnNames = ["network", "tx_hash", "log_index"],
        ),
    ],
    indexes = [
        Index(name = "ix_crypto_deposit_address", columnList = "address"),
        Index(name = "ix_crypto_deposit_status", columnList = "status"),
        Index(name = "ix_crypto_deposit_user", columnList = "user_id"),
    ],
)
class CryptoDeposit(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "crypto_address_id", nullable = false)
    val cryptoAddress: CryptoAddress,

    @Column(name = "network", nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    @Column(name = "token", nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,

    @Column(name = "address", nullable = false, length = 64)
    val address: String,

    @Column(name = "tx_hash", nullable = false, length = 80)
    val txHash: String,

    @Column(name = "log_index", nullable = false)
    val logIndex: Int = 0,

    @Column(name = "block_number", nullable = false)
    val blockNumber: Long,

    @Column(name = "amount", nullable = false, precision = 36, scale = 18)
    val amount: BigDecimal,

    @Column(name = "amount_usd", nullable = false, precision = 18, scale = 4)
    val amountUsd: BigDecimal,

    @Column(name = "confirmations", nullable = false)
    var confirmations: Int = 0,

    @Column(name = "status", nullable = false)
    @Enumerated(EnumType.STRING)
    var status: CryptoDepositStatus,

    @Column(name = "confirmed_at")
    var confirmedAt: Date? = null,

    @Column(name = "credited_at")
    var creditedAt: Date? = null,

    @Column(name = "swept_at")
    var sweptAt: Date? = null,

    @Column(name = "sweep_tx_hash", length = 80)
    var sweepTxHash: String? = null,
) : AbstractEntity()
