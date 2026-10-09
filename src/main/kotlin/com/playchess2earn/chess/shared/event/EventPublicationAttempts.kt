package com.playchess2earn.chess.shared.event

import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * The bookkeeping of [EventPublicationResubmission] (EG-510): one row per
 * incomplete publication it has resubmitted, in `event_publication_attempts`
 * (V131), beside Modulith's own `event_publication`.
 *
 * Every write is one statement, so two replicas reaching the same row at
 * once -- ShedLock does not promise one pass per period (EG-530) -- settle
 * it in Postgres: one takes the resubmission, the other finds it taken.
 */
@Repository
class EventPublicationAttempts(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /**
     * Takes [publication]'s next resubmission, as of [now], and answers which
     * one it is. Null when it is not to be resubmitted: it is complete or
     * gone, its last resubmission is newer than [cutoff] (it may still be
     * running), it has had [maxAttempts] already, or it is dead.
     *
     * A claim that waits on another one's uncommitted row sees it once that
     * commits, and takes nothing: the conflict is judged on the row as the
     * winner wrote it.
     */
    fun claim(
        publication: UUID,
        now: Instant,
        cutoff: Instant,
        maxAttempts: Int,
    ): Int? =
        jdbc
            .query(
                """
                insert into event_publication_attempts as a (publication_id, attempts, last_attempt_at)
                select p.id, 1, :now from event_publication p where p.id = :publication and p.completion_date is null
                on conflict (publication_id) do update
                   set attempts = a.attempts + 1, last_attempt_at = excluded.last_attempt_at
                 where a.last_attempt_at <= :cutoff and a.attempts < :maxAttempts and a.dead_at is null
                returning attempts
                """.trimIndent(),
                mapOf(
                    "publication" to publication,
                    "now" to Timestamp.from(now),
                    "cutoff" to Timestamp.from(cutoff),
                    "maxAttempts" to maxAttempts,
                ),
            ) { rs, _ -> rs.getInt("attempts") }
            .firstOrNull()

    /**
     * Marks dead, as of [now], every publication still incomplete whose
     * [maxAttempts]th resubmission is older than [cutoff] -- it had its time
     * to complete and did not -- and answers the ones it marked. Each is
     * marked once, whichever replica gets there.
     */
    fun markDead(
        now: Instant,
        cutoff: Instant,
        maxAttempts: Int,
    ): List<DeadEventPublication> =
        jdbc.query(
            """
            update event_publication_attempts a set dead_at = :now
              from event_publication p
             where p.id = a.publication_id and p.completion_date is null
               and a.dead_at is null and a.attempts >= :maxAttempts and a.last_attempt_at <= :cutoff
            returning $DEAD_COLUMNS
            """.trimIndent(),
            mapOf("now" to Timestamp.from(now), "cutoff" to Timestamp.from(cutoff), "maxAttempts" to maxAttempts),
            dead,
        )

    /**
     * Forgets the attempts of publications that completed (Modulith deletes
     * them, `completion-mode: DELETE`) or that an admin deleted.
     */
    fun forgetFinished() {
        jdbc.update(
            """
            delete from event_publication_attempts a
             where not exists (select 1 from event_publication p where p.id = a.publication_id and p.completion_date is null)
            """.trimIndent(),
            emptyMap<String, Any>(),
        )
    }

    /**
     * Deletes the incomplete publication [publication] without running it, and
     * says whether it was there. Its attempts are forgotten with the next pass.
     */
    fun discard(publication: UUID): Boolean =
        jdbc.update(
            "delete from event_publication where id = :publication and completion_date is null",
            mapOf("publication" to publication),
        ) > 0

    /** The dead publications, oldest death first, at most [limit]. */
    fun findDead(limit: Int): List<DeadEventPublication> =
        jdbc.query(
            """
            select $DEAD_COLUMNS
              from event_publication_attempts a join event_publication p on p.id = a.publication_id
             where a.dead_at is not null
             order by a.dead_at, a.publication_id
             limit :limit
            """.trimIndent(),
            mapOf("limit" to limit),
            dead,
        )

    /**
     * Deletes [publication] and its attempts if it is dead, and says whether
     * it was. A publication still being resubmitted is never deleted here.
     */
    fun deleteDead(publication: UUID): Boolean =
        jdbc.update(
            """
            with dead as (
                delete from event_publication_attempts where publication_id = :publication and dead_at is not null
                returning publication_id
            )
            delete from event_publication where id in (select publication_id from dead)
            """.trimIndent(),
            mapOf("publication" to publication),
        ) > 0

    private companion object {
        const val DEAD_COLUMNS =
            "a.publication_id, p.listener_id, p.event_type, p.serialized_event, p.publication_date, a.attempts, a.last_attempt_at, a.dead_at"

        val dead =
            RowMapper { rs, _ ->
                DeadEventPublication(
                    id = rs.getObject("publication_id", UUID::class.java),
                    listenerId = rs.getString("listener_id"),
                    eventType = rs.getString("event_type"),
                    serializedEvent = rs.getString("serialized_event"),
                    publishedAt = rs.getTimestamp("publication_date").toInstant(),
                    attempts = rs.getInt("attempts"),
                    lastAttemptAt = rs.getTimestamp("last_attempt_at").toInstant(),
                    deadAt = rs.getTimestamp("dead_at").toInstant(),
                )
            }
    }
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
