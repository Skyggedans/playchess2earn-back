package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.Date

@Repository
interface CryptoWithdrawalConfirmationRepository : JpaRepository<CryptoWithdrawalConfirmation, Long> {
    /** The account's live challenge, if it has one. At most one exists (V106). */
    fun findFirstByUserIdAndConsumedAtIsNull(userId: Long): CryptoWithdrawalConfirmation?

    /**
     * The challenge sent last, of any kind — what the resend cooldown is
     * measured from. By when it was sent, never by id (EG-513): each replica
     * hands out ids from a block of its own.
     */
    fun findFirstByUserIdOrderByCreatedAtDescIdDesc(userId: Long): CryptoWithdrawalConfirmation?

    /** How many have been asked for lately, for the hourly ceiling. */
    fun countByUserIdAndCreatedAtAfter(userId: Long, createdAt: Date): Long

    fun deleteAllByUserId(userId: Long)

    @Modifying
    @Query("delete from CryptoWithdrawalConfirmation c where c.createdAt < :before")
    fun deleteAllCreatedBefore(@Param("before") before: Date): Int
}
