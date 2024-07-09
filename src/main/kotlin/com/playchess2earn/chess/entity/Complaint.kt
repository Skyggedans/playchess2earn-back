package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.ComplaintStatus
import jakarta.persistence.*
import java.util.*

@Entity
@Table(name = "complaints")
class Complaint(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column
    val gameId: String,

    @Column
    val nickname: String,

    @Column
    val reason: String,

    @Column
    val createdBy: String,

    @Column
    @Enumerated(EnumType.STRING)
    val status: ComplaintStatus,

    @Column
    val active: Boolean = false,
) : AbstractEntity()

fun Complaint.copy(
    id: Long? = this.id,
    gameId: String = this.gameId,
    nickname: String = this.nickname,
    reason: String = this.reason,
    createdBy: String = this.createdBy,
    status: ComplaintStatus = this.status,
    active: Boolean = this.active,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): Complaint = Complaint(
    id = id,
    gameId = gameId,
    nickname = nickname,
    reason = reason,
    createdBy = createdBy,
    status = status,
    active = active
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}