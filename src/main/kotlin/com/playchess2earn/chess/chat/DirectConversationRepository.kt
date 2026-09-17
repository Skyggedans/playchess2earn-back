package com.playchess2earn.chess.chat

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface DirectConversationRepository : JpaRepository<DirectConversation, Long> {
    fun findByLowUserIdAndHighUserId(lowUserId: Long, highUserId: Long): DirectConversation?

    /**
     * Creates the thread for a pair unless it is already there.
     *
     * Native and `ON CONFLICT DO NOTHING` because the alternative — check, then
     * insert, then catch the violation and re-read — cannot work inside one
     * transaction: the violation marks it rollback-only, so the recovery read
     * fails too. This raises nothing, so there is nothing to recover from.
     *
     * `flushAutomatically` so any pending JPA work is written first and the
     * follow-up read sees a consistent picture; deliberately NOT
     * `clearAutomatically`, which would detach entities the caller still holds.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        insert into direct_conversations (low_user_id, high_user_id, room_key, created_at, updated_at)
        values (:low, :high, :roomKey, now(), now())
        on conflict (low_user_id, high_user_id) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("low") low: Long,
        @Param("high") high: Long,
        @Param("roomKey") roomKey: String,
    ): Int

    /**
     * The inbox: most recently active first, never-used threads last.
     *
     * Bounded by the caller's [Pageable]. An account with thousands of threads
     * is not hypothetical — one that has been spammed has exactly that — and an
     * unbounded read here is both the response size and an O(n) unread count
     * behind it.
     */
    @Query(
        """
        select c from DirectConversation c
        where c.lowUserId = :userId or c.highUserId = :userId
        order by c.lastMessageAt desc nulls last
        """,
    )
    fun findAllForUser(
        @Param("userId") userId: Long,
        pageable: Pageable,
    ): List<DirectConversation>
}
