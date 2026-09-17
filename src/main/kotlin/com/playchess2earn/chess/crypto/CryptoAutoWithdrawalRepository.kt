package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface CryptoAutoWithdrawalRepository : JpaRepository<CryptoAutoWithdrawal, Long> {
    fun findByUserId(userId: Long): CryptoAutoWithdrawal?

    fun findAllByEnabledTrue(): List<CryptoAutoWithdrawal>

    /** Ids only: the batch must not carry detached entities across transactions. */
    @Query("select a.id from CryptoAutoWithdrawal a where a.enabled = true")
    fun findAllEnabledIds(): List<Long>

    /**
     * Switches the user's standing instruction off, if one is currently on.
     * A targeted bulk update rather than a load-mutate-save round trip, so a
     * caller pausing on a withdrawal's terminal outcome never has to rebuild
     * the (immutable) entity just to flip one column.
     *
     * Returns the number of rows changed (0 or 1) — 0 when the instruction was
     * already off or the user never had one, both fine to ignore.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update CryptoAutoWithdrawal a set a.enabled = false where a.user.id = :userId and a.enabled = true")
    fun disableForUser(
        @Param("userId") userId: Long,
    ): Int
}
