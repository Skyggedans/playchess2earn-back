package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.Notification
import org.springframework.data.jpa.repository.JpaRepository
import java.util.*

interface NotificationRepository : JpaRepository<Notification, Long> {
    override fun findById(id: Long): Optional<Notification>
    fun findByIdAndToUserId(id: Long, userId: Long): Notification?
    fun findAllByToUserId(userId: Long): List<Notification>
    fun findAllByToUserIdAndRead(userId: Long, read: Boolean): List<Notification>
    fun deleteByToUserId(userId: Long)
}