package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

interface UserBalanceRepository : JpaRepository<UserBalance, Long> {
    fun findByUserIdAndCurrency(
        userId: Long,
        currency: String,
    ): UserBalance?

    /** Total custody: available + pending across all USD balances (for reconciliation). */
    @Query("select coalesce(sum(b.availableAmount + b.pendingAmount), 0) from UserBalance b where b.currency = 'USD'")
    fun totalCustodyUsd(): BigDecimal

    /**
     * Opens [userId]'s balance in [currency] at zero, unless it is already
     * open (EG-616).
     *
     * Native and `ON CONFLICT DO NOTHING` because check, insert, catch the
     * violation and re-read cannot work inside one transaction: the violation
     * marks it rollback-only and Postgres refuses every later statement, so the
     * re-read fails too. Here a concurrent first credit waits for the other
     * insert to commit, then inserts nothing, and the caller's next read finds
     * the row the other one opened.
     *
     * The id comes from the entity's own sequence, as Hibernate's would.
     * `flushAutomatically` writes any pending JPA work first; deliberately NOT
     * `clearAutomatically`, which would detach entities the caller still holds.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        insert into user_balances (id, user_id, currency, available_amount, pending_amount, version, created_at, updated_at)
        values (nextval('user_balances_seq'), :userId, :currency, 0, 0, 0, now(), now())
        on conflict (user_id, currency) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("userId") userId: Long,
        @Param("currency") currency: String,
    ): Int
}
