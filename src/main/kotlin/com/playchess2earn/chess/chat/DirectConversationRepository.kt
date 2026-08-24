package com.playchess2earn.chess.chat

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface DirectConversationRepository : JpaRepository<DirectConversation, Long> {
    fun findByLowUserIdAndHighUserId(lowUserId: Long, highUserId: Long): DirectConversation?

    /** The inbox: most recently active first, never-used threads last. */
    @Query(
        """
        select c from DirectConversation c
        where c.lowUserId = :userId or c.highUserId = :userId
        order by c.lastMessageAt desc nulls last
        """,
    )
    fun findAllForUser(@Param("userId") userId: Long): List<DirectConversation>
}
