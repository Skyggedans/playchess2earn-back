package com.playchess2earn.chess.friend

import com.playchess2earn.chess.user.User
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface UserBlockRepository : JpaRepository<UserBlock, Long> {
    /**
     * Blocks [blockedId] for [blockerId], unless they already are.
     *
     * Native and `ON CONFLICT DO NOTHING` rather than check-then-insert, for
     * the reason `GameBookmarkRepository.insertIfAbsent` gives: a double tap
     * would otherwise raise the unique violation, and a caught violation still
     * fails the transaction (EG-622).
     */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        insert into user_blocks (blocker_id, blocked_id, created_at, updated_at)
        values (:blockerId, :blockedId, now(), now())
        on conflict (blocker_id, blocked_id) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("blockerId") blockerId: Long,
        @Param("blockedId") blockedId: Long,
    )

    /** Unblocks. Removing a block that is not there is not an error. */
    @IgnorableReturnValue
    @Transactional
    @Modifying
    fun deleteByBlockerIdAndBlockedId(
        blockerId: Long,
        blockedId: Long,
    )

    fun existsByBlockerIdAndBlockedId(
        blockerId: Long,
        blockedId: Long,
    ): Boolean

    /** Whether either of the two has blocked the other. */
    @Query(
        """
        select count(b) > 0 from UserBlock b
        where (b.blockerId = :a and b.blockedId = :b)
           or (b.blockerId = :b and b.blockedId = :a)
        """,
    )
    fun existsEitherWay(
        @Param("a") a: Long,
        @Param("b") b: Long,
    ): Boolean

    /** The accounts [blockerId] has blocked, newest block first. */
    @Query(
        """
        select u from User u, UserBlock b
        where b.blockerId = :blockerId and u.id = b.blockedId
        order by b.createdAt desc, b.id desc
        """,
    )
    fun findBlockedUsers(
        @Param("blockerId") blockerId: Long,
    ): List<User>
}
