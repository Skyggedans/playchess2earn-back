package com.playchess2earn.chess.notification

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.*


interface NotificationRepository : JpaRepository<Notification, Long> {
    override fun findById(id: Long): Optional<Notification>

    fun findByIdAndToUserId(id: Long, userId: Long): Notification?

    fun findAllByToUserIdAndRead(userId: Long, read: Boolean): List<Notification>

    /**
     * The inbox feed: read and unread together, newest first.
     *
     * Distinct from [findAllByToUserIdAndRead] — that one backs the STOMP seed
     * and the badge, which only ever care about unread. This one backs the bell
     * and the notifications page, where marking something read must not make it
     * vanish out from under the user's cursor.
     */
    fun findAllByToUserIdOrderByCreatedAtDesc(userId: Long, pageable: Pageable): Page<Notification>

    fun countByToUserIdAndRead(userId: Long, read: Boolean): Long

    /** Every notification of one type about one thing, for a given reader. */
    fun findAllByToUserIdAndTypeAndTargetId(
        toUserId: Long,
        type: NotificationType,
        targetId: String,
    ): List<Notification>

    fun findAllByToUserIdAndFromUserIdAndType(
        toUserId: Long,
        fromUserId: Long,
        type: NotificationType,
    ): List<Notification>

    fun findAllByLobbyGameIdAndType(lobbyGameId: String, type: NotificationType): List<Notification>

    /**
     * Marks one notification read, scoped to its owner in the same statement so
     * a guessed id cannot touch somebody else's row. Returns the number of rows
     * updated: 0 means "not yours, or gone".
     */
    @Modifying
    @Query("update Notification n set n.read = true where n.id = :id and n.toUser.id = :userId")
    fun markRead(@Param("id") id: Long, @Param("userId") userId: Long): Int

    /** Clears the whole badge in one statement rather than N entity saves. */
    @IgnorableReturnValue
    @Modifying
    @Query("update Notification n set n.read = true where n.toUser.id = :userId and n.read = false")
    fun markAllRead(@Param("userId") userId: Long): Int

    fun deleteByToUserId(userId: Long)
}
