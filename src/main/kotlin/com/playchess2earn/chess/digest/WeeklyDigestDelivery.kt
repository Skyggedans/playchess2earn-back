package com.playchess2earn.chess.digest

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Temporal
import jakarta.persistence.TemporalType
import java.time.LocalDate
import java.util.Date

/**
 * The last ISO week a player's digest went out for (EG-765) — what makes the
 * digest once a week however often the job runs. One row per player, moved
 * forward only by [WeeklyDigestDeliveryRepository.claim].
 *
 * No FK on the user, as on `user_blocks`: a delivery record must never be
 * what stops an account from being deleted.
 */
@Entity
@Table(name = "weekly_digest_deliveries")
class WeeklyDigestDelivery(
    @Id
    @Column(name = "user_id")
    val userId: Long,
    /** The Monday the reported week began on, in UTC. */
    @Column(name = "week_start", nullable = false)
    val weekStart: LocalDate,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "sent_at", nullable = false)
    val sentAt: Date,
)
