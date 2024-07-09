package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.Notification
import org.springframework.data.repository.CrudRepository
import java.util.*

interface NotificationRepository : CrudRepository<Notification, Long> {
    override fun findById(id: Long): Optional<Notification>
    fun findByIdAndToUserId(id: Long, userId: Long): Notification?
    fun findAllByToUserId(userId: Long): List<Notification>
    fun findAllByToUserIdAndRead(userId: Long, read: Boolean): List<Notification>
    fun deleteByToUserId(userId: Long)
}