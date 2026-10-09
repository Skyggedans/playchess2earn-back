package com.playchess2earn.chess.shared.event

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

/** Scaffolding (EG-510, RED): keeps no count, as Modulith's replay at boot kept none. */
@Repository
class EventPublicationAttempts(
    @Suppress("unused") private val jdbc: NamedParameterJdbcTemplate,
) {
    fun claim(
        publication: UUID,
        now: Instant,
        cutoff: Instant,
        maxAttempts: Int,
    ): Int? = 1

    fun findDead(): List<DeadEventPublication> = emptyList()

    fun deleteDead(publication: UUID): Boolean = false
}

/** A publication that failed every resubmission it was allowed, as an admin reads it. */
data class DeadEventPublication(
    val id: UUID,
    val listenerId: String,
    val eventType: String,
    val serializedEvent: String,
    val publishedAt: Instant,
    val attempts: Int,
    val lastAttemptAt: Instant,
    val deadAt: Instant,
)
