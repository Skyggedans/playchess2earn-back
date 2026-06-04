package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.BalanceTxType
import jakarta.persistence.*
import java.math.BigDecimal

/**
 * Единый журнал всех движений [UserBalance].
 *
 * Каждая операция (крипто-депозит, фиатное пополнение, выигрыш, проигрыш, резерв ставки,
 * комиссия, ручная корректировка) создаёт запись здесь. Используется для аудита,
 * отчётности и быстрого восстановления истории баланса.
 *
 *   - [amount] — знаковая сумма (+ зачисление / − списание).
 *   - [balanceAfter] — баланс после операции (snapshot, чтобы не пересчитывать).
 *   - [referenceType] + [referenceId] — полиморфная ссылка на сущность-источник
 *     (например, "CryptoDeposit" + id депозита, или "GameMove" + id хода).
 */
@Entity
@Table(
    name = "balance_transactions",
    indexes = [
        Index(name = "ix_balance_tx_user", columnList = "user_id"),
        Index(name = "ix_balance_tx_type", columnList = "type"),
        Index(name = "ix_balance_tx_ref", columnList = "reference_type,reference_id"),
    ],
)
class BalanceTransaction(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "type", nullable = false)
    @Enumerated(EnumType.STRING)
    val type: BalanceTxType,

    @Column(name = "amount", nullable = false, precision = 18, scale = 4)
    val amount: BigDecimal,

    @Column(name = "balance_after", nullable = false, precision = 18, scale = 4)
    val balanceAfter: BigDecimal,

    @Column(name = "currency", nullable = false, length = 10)
    val currency: String,

    @Column(name = "reference_id")
    val referenceId: Long? = null,

    @Column(name = "reference_type", length = 50)
    val referenceType: String? = null,
) : AbstractEntity()
