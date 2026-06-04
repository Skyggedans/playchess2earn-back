package com.playchess2earn.chess.entity

import jakarta.persistence.*
import java.math.BigDecimal

/**
 * Внутренний баланс пользователя — единая сущность для крипты и (будущих) фиатных шлюзов.
 *
 * Не привязан к источнику средств: и крипто-депозит, и фиатное пополнение приводят к
 * увеличению [availableAmount] здесь. Игровая логика и выводы работают только с этим балансом,
 * не зная про блокчейн.
 *
 *   - [availableAmount] — свободные средства, доступные для игр и вывода.
 *   - [pendingAmount] — зарезервировано под текущий вывод или ставку (нельзя потратить дважды).
 *   - [version] — Hibernate `@Version` для optimistic locking: предотвращает race condition
 *     при параллельных списаниях/зачислениях.
 *
 * Уникальность (user_id, currency). На старте используем единственную валюту "USD".
 */
@Entity
@Table(
    name = "user_balances",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_user_balance_currency", columnNames = ["user_id", "currency"]),
    ],
)
class UserBalance(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "currency", nullable = false, length = 10)
    val currency: String,

    @Column(name = "available_amount", nullable = false, precision = 18, scale = 4)
    var availableAmount: BigDecimal = BigDecimal.ZERO,

    @Column(name = "pending_amount", nullable = false, precision = 18, scale = 4)
    var pendingAmount: BigDecimal = BigDecimal.ZERO,

    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0,
) : AbstractEntity()
